package app.barebone.ui.consent

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.barebone.BareboneApp
import app.barebone.data.ConsentBinding
import app.barebone.R
import app.barebone.bridge.BridgeService
import app.barebone.bridge.SpecialAsks
import app.barebone.catalog.Capability
import app.barebone.catalog.Risk
import app.barebone.catalog.isGranted
import app.barebone.permissions.OsPermissionHelper
import app.barebone.registry.WebsiteApps
import app.barebone.registry.ConsentPayload
import app.barebone.registry.decodeConsentPayload
import app.barebone.registry.encode
import app.barebone.ui.OverlayGuard
import app.barebone.ui.host.WebViewHostActivity
import app.barebone.ui.theme.AppBareboneTheme
import app.barebone.registry.BareboneTool
import app.barebone.agent.ToolRunner
import app.barebone.data.InstalledWebApp
import app.barebone.workspace.MyAppsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ConsentActivity : ComponentActivity() {
    private var pendingCaps: List<Capability> = emptyList()
    private var askedRuntime = false
    private var askedSmsRole = false
    private var askedDialerRole = false

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { continueInstall() }

    private val roleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { continueInstall() }

    private var onReadyToInstall: (() -> Unit)? = null

    /** Set when this screen is a point-of-use ask for one plain capability (see [pointOfUseIntent]). */
    private var pointOfUseToken: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OverlayGuard.protect(this)
        enableEdgeToEdge()
        // Read first, so even an early finish() releases the point-of-use waiter in onDestroy.
        pointOfUseToken = intent.getStringExtra(EXTRA_ASK_TOKEN)
        val raw = intent.getStringExtra(EXTRA_MANIFEST_JSON) ?: run { finish(); return }
        val payload = runCatching { decodeConsentPayload(raw) }.getOrElse { finish(); return }
        val name = payload.name
        val startUrl = payload.startUrl
        val origin = payload.origin
        val manifestUrl = payload.manifestUrl
        val http = payload.http
        val slug = intent.getStringExtra(EXTRA_WORKSPACE_SLUG)
        val newCapsOnly = intent.getBooleanExtra(EXTRA_NEW_CAPS, false)
        val skipLaunch = intent.getBooleanExtra(EXTRA_SKIP_LAUNCH, false) || pointOfUseToken != null
        val caps = payload.capabilities.mapNotNull { Capability.fromId(it) }
        val allCaps = payload.allCapabilities.mapNotNull { Capability.fromId(it) }
            .ifEmpty { caps }
        // A point-of-use ask shows exactly the one plain capability it was opened for, and nothing else.
        if (pointOfUseToken != null) {
            val only = intent.getStringArrayListExtra(EXTRA_ONLY_CAPABILITIES)?.toSet()
            if (only.isNullOrEmpty() || caps.size != only.size || caps.map { it.id }.toSet() != only ||
                caps.any { it.risk == Risk.SPECIAL }
            ) {
                finish()
                return
            }
        }
        // Special access is never granted here. It is listed under "Asks later" with no
        // checkbox; installing writes it as DENIED and the dashboard sheet is the only way to allow it.
        val normalCaps = caps.filter { it.risk != Risk.SPECIAL }
        val specialCaps = caps.filter { it.risk == Risk.SPECIAL }
        pendingCaps = normalCaps
        val depsAppId = slug?.let { MyAppsStore.webAppId(it) }
        setContent {
            AppBareboneTheme {
                val enabled = remember { mutableStateMapOf<String, Boolean>().apply { normalCaps.forEach { put(it.id, true) } } }
                var reasons by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
                // Capability id -> "This replaces <App> as your <group> app." for exclusive groups held elsewhere.
                var replaces by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
                var error by remember { mutableStateOf<String?>(null) }
                var depsChecked by remember { mutableStateOf(false) }
                // Agent tools the app declares, listed by name and description; allowing the install allows them.
                var tools by remember { mutableStateOf<List<BareboneTool>>(emptyList()) }
                // The websites a `passkeys` row is for, shown under that row.
                var passkeySites by remember { mutableStateOf<List<String>>(emptyList()) }
                val scope = rememberCoroutineScope()
                LaunchedEffect(depsAppId) {
                    // The manifest this screen shows, hashed before anything is read from it.
                    shownManifestHash = depsAppId?.let { id ->
                        withContext(Dispatchers.IO) {
                            runCatching { BareboneApp.instance.repository.servedManifestHash(id, slug) }.getOrNull()
                        }
                    }
                    if (depsAppId != null && caps.any { it == app.barebone.catalog.Capability.WEBAUTHN }) {
                        passkeySites = withContext(Dispatchers.IO) {
                            runCatching { BareboneApp.instance.repository.passkeyRpIdsFor(depsAppId, slug) }.getOrDefault(emptyList())
                        }
                    }
                    // A point-of-use ask has no tools to settle: only its capability.
                    if (pointOfUseToken != null) {
                        depsChecked = true
                        return@LaunchedEffect
                    }
                    tools = depsAppId?.let { id ->
                        withContext(Dispatchers.IO) {
                            runCatching { BareboneApp.instance.repository.unconsentedTools(id, slug) }
                                .getOrDefault(emptyList())
                        }
                    }.orEmpty()
                    reasons = withContext(Dispatchers.IO) {
                        // The app's own reason for each capability, else the catalog's plain description.
                        (normalCaps + specialCaps).associate { cap ->
                            cap.id to runCatching {
                                BareboneApp.instance.repository.reasonFor(depsAppId ?: "", slug, cap)
                            }.getOrDefault(cap.description)
                        }
                    }
                    replaces = withContext(Dispatchers.IO) {
                        val repo = BareboneApp.instance.repository
                        normalCaps.mapNotNull { cap ->
                            val group = cap.exclusiveGroup ?: return@mapNotNull null
                            val holder = runCatching { repo.specialHolder(group) }.getOrNull()
                                ?.takeIf { it != depsAppId } ?: return@mapNotNull null
                            val holderName = runCatching { repo.getApp(holder)?.name }.getOrNull() ?: "another app"
                            cap.id to ConsentText.replacesHolder(holderName, group)
                        }.toMap()
                    }
                    depsChecked = true
                    // Nothing left to ask: an app opened only for tools already settled.
                    if (caps.isEmpty() && tools.isEmpty() && depsAppId != null) {
                        if (skipLaunch) setResult(RESULT_OK) else startActivity(WebViewHostActivity.intent(this@ConsentActivity, depsAppId))
                        finish()
                    }
                }
                val onlyTools = caps.isEmpty() && tools.isNotEmpty()
                Scaffold(containerColor = MaterialTheme.colorScheme.background) { pad ->
                    Column(
                        Modifier
                            .padding(pad)
                            .padding(16.dp)
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            when {
                                onlyTools -> "Allow agent tools for $name"
                                newCapsOnly -> "Allow new access for $name"
                                // A my-app's files are already on the phone (installed from a site or made here), so this only asks for access.
                                slug != null -> "Allow access for $name"
                                else -> "Install $name"
                            },
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(origin, style = MaterialTheme.typography.bodySmall)
                        if (http) {
                            Text(
                                "This origin is HTTP. On a local network someone else could impersonate this address and use any capabilities you grant.",
                                color = MaterialTheme.colorScheme.error,
                            )
                            Text(
                                "Location, camera, and microphone will not work on HTTP. Chromium blocks those APIs on insecure origins. Use HTTPS or a *.localhost URL to test them.",
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (normalCaps.isNotEmpty()) {
                            Text(
                                "What you allow here reaches your phone's data, such as contacts or files. You can change it later in Settings.",
                            )
                        }
                        normalCaps.forEach { cap ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = enabled[cap.id] == true, onCheckedChange = { enabled[cap.id] = it })
                                Column {
                                    Text(cap.title, style = MaterialTheme.typography.titleSmall)
                                    Text(reasons[cap.id] ?: cap.description, style = MaterialTheme.typography.bodySmall)
                                    if (cap == app.barebone.catalog.Capability.WEBAUTHN && passkeySites.isNotEmpty()) {
                                        Text("Websites: ${passkeySites.joinToString()}", style = MaterialTheme.typography.bodySmall)
                                    }
                                    replaces[cap.id]?.let { line ->
                                        Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                        if (specialCaps.isNotEmpty()) {
                            Text("Asks later", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Special permissions are not given now. If you want the app to have one, " +
                                    "allow it later from the app's card in Settings.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            specialCaps.forEach { cap ->
                                Column {
                                    Text(cap.title, style = MaterialTheme.typography.titleSmall)
                                    Text(reasons[cap.id] ?: cap.description, style = MaterialTheme.typography.bodySmall)
                                    if (!cap.available) {
                                        Text(
                                            "Not available yet.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        if (tools.isNotEmpty()) {
                            Text("Tools the agent can call: ${tools.joinToString { it.name }}", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "The agent in the launcher can run these without asking each time. They run with this app's " +
                                    "permissions, and what they return goes to the agent as untrusted data. You can switch them off " +
                                    "from the app's card in Settings.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            tools.forEach { tool ->
                                Column {
                                    Text(tool.name, style = MaterialTheme.typography.titleSmall)
                                    Text(tool.description, style = MaterialTheme.typography.bodySmall)
                                    if (tool.isolate) {
                                        Text(
                                            if (ToolRunner.isolateSupported()) "Pure computation: no permissions, no network."
                                            else "Not available: this device has no isolated JavaScript engine.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        Button(enabled = depsChecked, onClick = {
                            val selected = normalCaps.filter { enabled[it.id] == true }
                            // An isolate tool is only allowed where the device can run it; the rest stay unallowed.
                            val shownTools = tools.filter { !it.isolate || ToolRunner.isolateSupported() }
                            if (selected.isEmpty() && normalCaps.isNotEmpty() && !newCapsOnly) {
                                error = "Select at least one capability, or cancel."
                                return@Button
                            }
                            scope.launch {
                                // Checked before anything is downloaded or written.
                                if (!manifestStillShown(depsAppId, slug)) return@launch
                                approve(
                                    name,
                                    startUrl,
                                    origin,
                                    manifestUrl,
                                    allCaps,
                                    caps,
                                    selected,
                                    slug,
                                    payload.catalogHash,
                                    payload.existingAppId,
                                    skipLaunch,
                                    shownTools,
                                )
                            }
                        }) {
                            Text(
                                when {
                                    onlyTools -> "Allow"
                                    newCapsOnly -> "Allow"
                                    slug != null -> if (skipLaunch) "Allow" else "Allow and open"
                                    else -> "Allow and install"
                                },
                            )
                        }
                        if (pointOfUseToken != null) {
                            // "Not now" asks again later (after the 30 s cooldown the bridge keeps); "Don't ask again" is final.
                            TextButton(enabled = depsChecked, onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        BareboneApp.instance.repository.refuseConsent(slug, payload.existingAppId, caps, byUser = false)
                                    }
                                    finish()
                                }
                            }) { Text(stringResource(R.string.consent_not_now)) }
                            TextButton(enabled = depsChecked, onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        BareboneApp.instance.repository.refuseConsent(slug, payload.existingAppId, caps, byUser = true)
                                    }
                                    finish()
                                }
                            }) { Text(stringResource(R.string.consent_dont_ask_again)) }
                        } else {
                            TextButton(onClick = { finish() }) { Text("Cancel") }
                        }
                    }
                }
            }
        }
    }

    private suspend fun approve(
        name: String,
        startUrl: String,
        origin: String,
        manifestUrl: String,
        allCaps: List<Capability>,
        shown: List<Capability>,
        selected: List<Capability>,
        slug: String?,
        catalogHash: String?,
        existingAppId: String?,
        skipLaunch: Boolean,
        shownTools: List<BareboneTool>,
    ) {
        val repo = BareboneApp.instance.repository
        val installed = if (slug != null) {
            val app = repo.applyWorkspaceConsent(slug, shown, selected)
            if (!skipLaunch) repo.touchWorkspaceOpened(app.id)
            app
        } else if (existingAppId != null && repo.websiteRow(existingAppId) != null) {
            // An installed website: only point-of-use asks come here (camera, microphone, location, `barebone` capabilities).
            repo.applyWebsiteConsent(existingAppId, shown, selected)
        } else {
            finish()
            return
        }
        if (pointOfUseToken == null) {
            repo.recordToolConsent(installed.id, slug, shownTools)
        }
        pendingInstallId = installed.id
        pendingCaps = selected
        onReadyToInstall = {
            if (skipLaunch) {
                setResult(RESULT_OK)
                finish()
            } else {
                startActivity(WebViewHostActivity.intent(this, installed.id))
                finish()
            }
        }
        continueInstall()
    }

    private var pendingInstallId: String? = null

    /** [ConsentBinding.hash] of the manifest when this screen read it; null until then. */
    private var shownManifestHash: String? = null

    /**
     * Allow counts only for the manifest the user saw. If it changed while this screen
     * was open, nothing is written and the screen opens again on the new manifest (a point-of-use
     * ask just ends; the app's next call asks again). False when this screen handed over.
     */
    private suspend fun manifestStillShown(appId: String?, slug: String?): Boolean {
        appId ?: return true
        val current = withContext(Dispatchers.IO) {
            runCatching { BareboneApp.instance.repository.servedManifestHash(appId, slug) }.getOrNull()
        }
        if (ConsentBinding.stillShown(shownManifestHash, current)) return true
        if (pointOfUseToken == null) startActivity(Intent(intent))
        finish()
        return false
    }

    override fun onDestroy() {
        super.onDestroy()
        // The point-of-use waiter ends when this screen ends for good; a rotation is not the end.
        if (isFinishing) pointOfUseToken?.let { SpecialAsks.closed(it) }
    }

    private fun continueInstall() {
        val caps = pendingCaps
        // Android's runtime dialog follows Allow in this same step, a point-of-use ask included: left to
        // OsPermissions.ensure it needed another tap, so the user met it only on a later use. Once Android grants it
        // here, ensure finds it held and shows nothing more.
        // DEVICE-UNCHECKED (consent-runtime): a website calls location (or the camera) from a tap: the Allow sheet,
        // then Android's dialog right away, then the call works on that same tap. Deny Android's dialog: the call
        // fails, and the next tap asks Android again (until Android itself stops asking).
        val missing = OsPermissionHelper.missingRuntime(this, caps)
        if (missing.isNotEmpty() && !askedRuntime) {
            askedRuntime = true
            permLauncher.launch(missing.toTypedArray())
            return
        }
        // an app with SMS or calls capabilities also needs Barebone to be the default SMS or phone app.
        if (OsPermissionHelper.needsSmsRole(this, caps) && !askedSmsRole) {
            askedSmsRole = true
            val intent = OsPermissionHelper.smsRoleIntent(this)
            if (intent != null) {
                roleLauncher.launch(intent)
                return
            }
        }
        if (OsPermissionHelper.needsDialerRole(this, caps) && !askedDialerRole) {
            askedDialerRole = true
            val intent = OsPermissionHelper.dialerRoleIntent(this)
            if (intent != null) {
                roleLauncher.launch(intent)
                return
            }
        }
        BridgeService.start(this)
        onReadyToInstall?.invoke()
        onReadyToInstall = null
    }

    companion object {
        const val EXTRA_MANIFEST_JSON = "manifestJson"
        const val EXTRA_WORKSPACE_SLUG = "workspaceSlug"
        const val EXTRA_NEW_CAPS = "newCaps"
        const val EXTRA_SKIP_LAUNCH = "skipLaunch"
        const val EXTRA_ASK_TOKEN = "askToken"
        const val EXTRA_ONLY_CAPABILITIES = "onlyCapabilities"

        /**
         * The consent screen for a set of plain launcher capabilities of an installed app, opened at the point of use
         * ([SpecialAsk]). It lists only those, each ticked by default; it writes only their grants, and only when the
         * user taps Allow. Special capabilities are refused here.
         *
         * An installed website is named by [ConsentPayload.existingAppId]. Any other app that is neither workspace nor
         * website gets null, so the call returns the hinted error instead of asking.
         */
        fun pointOfUseIntent(context: Context, app: InstalledWebApp, capabilities: List<Capability>, askToken: String): Intent? {
            if (capabilities.isEmpty() || capabilities.any { it.risk == Risk.SPECIAL }) return null
            val slug = app.workspaceSlug
            val website = slug == null && app.tier == WebsiteApps.TIER
            if (slug == null && !website) return null
            val json = ConsentPayload(
                existingAppId = if (website) app.id else null,
                name = app.name,
                startUrl = app.startUrl,
                origin = app.origin,
                manifestUrl = app.manifestUrl,
                http = false,
                capabilities = capabilities.map { it.id },
            ).encode()
            return Intent(context, ConsentActivity::class.java)
                .putExtra(EXTRA_MANIFEST_JSON, json)
                .putExtra(EXTRA_WORKSPACE_SLUG, slug)
                .putExtra(EXTRA_NEW_CAPS, true)
                .putExtra(EXTRA_SKIP_LAUNCH, true)
                .putExtra(EXTRA_ASK_TOKEN, askToken)
                .putStringArrayListExtra(EXTRA_ONLY_CAPABILITIES, ArrayList(capabilities.map { it.id }))
        }

        fun workspaceIntent(
            context: Context,
            slug: String,
            name: String,
            startUrl: String,
            origin: String,
            manifestUrl: String,
            pending: List<Capability>,
            newCapsOnly: Boolean,
            skipLaunch: Boolean = false,
        ): Intent {
            val json = ConsentPayload(
                name = name,
                startUrl = startUrl,
                origin = origin,
                manifestUrl = manifestUrl,
                http = false,
                capabilities = pending.map { it.id },
            ).encode()
            return Intent(context, ConsentActivity::class.java)
                .putExtra(EXTRA_MANIFEST_JSON, json)
                .putExtra(EXTRA_WORKSPACE_SLUG, slug)
                .putExtra(EXTRA_NEW_CAPS, newCapsOnly)
                .putExtra(EXTRA_SKIP_LAUNCH, skipLaunch)
        }
    }
}
