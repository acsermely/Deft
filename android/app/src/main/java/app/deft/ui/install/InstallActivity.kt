package app.deft.ui.install

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Window
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.deft.BuildConfig
import app.deft.DeftApp
import app.deft.registry.InstallGate
import app.deft.registry.WebsiteApps
import app.deft.catalog.Capability
import app.deft.ui.host.WebViewHostActivity
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.remember
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import app.deft.ui.OverlayGuard
import app.deft.ui.theme.AppDeftTheme
import app.deft.ui.workspace.WorkspaceLaunchActivity
import app.deft.util.toHex
import app.deft.workspace.DeftPackage
import app.deft.workspace.InstallLink
import app.deft.workspace.MyAppsStore
import app.deft.workspace.PackageInstaller
import app.deft.workspace.SiteDownload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/**
 * The sheet for `https://deft.fyi/i#src=<url>`, `deft://install?src=<url>`, `web+deft:install?src=<url>`, a plain
 * https address, or no address at all (the launcher's "Add website": a field to type one). A site with a
 * `deft-package.json` is a Deft package: the sheet shows what it declares and its files download after Install.
 * Any other site installs as a website ([WebsiteApps]): its W3C manifest (or page title and icon) is read and it runs
 * from its own origin.
 */
class InstallActivity : ComponentActivity() {
    internal class Cap(val title: String, val reason: String)

    internal class Offer(
        val prepared: MyAppsStore.PreparedInstall,
        val name: String,
        val icon: ImageBitmap?,
        val host: String,
        val fingerprint: String?,
        val installedVersion: String?,
        val caps: List<Cap>,
        val network: List<String>,
        val fileCount: Int,
        val totalBytes: Long,
    )

    internal class SiteOffer(
        val offer: WebsiteApps.Offer,
        val icon: ImageBitmap?,
        val host: String,
        val caps: List<Cap>,
    )

    internal sealed interface State {
        /** No address came with the intent: ask for one. */
        data object AskUrl : State
        data object Loading : State

        /** A plain website (no `deft-package.json`). */
        data class WebsiteReady(val site: SiteOffer) : State
        data class WebsiteDone(val appId: String) : State
        data class Error(val text: String) : State

        /** This build cannot install the app (it declares a capability the catalog lacks); [text] says which. */
        data class Refused(val text: String) : State
        data class Ready(val offer: Offer) : State
        data class Downloading(val doneBytes: Long, val totalBytes: Long) : State

        /** Downloaded; lint and the swap into place are running. */
        data object Finishing : State
        data class Done(val slug: String) : State
    }

    /** Holds the install across configuration changes, so a rotation neither refetches nor cancels it. */
    private val model: InstallModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        // The sheet draws its own heading; the dialog theme would add a window title ("Deft") above it.
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        OverlayGuard.protect(this)
        enableEdgeToEdge()
        setContent {
            AppDeftTheme {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
                    Column(
                        Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val s = model.state
                        LaunchedEffect(s) {
                            // A recreated activity runs this again for the same Done; the model hands the launch out once.
                            if (s is State.Done && model.claimLaunch()) {
                                startActivity(WorkspaceLaunchActivity.intent(this@InstallActivity, s.slug))
                                finish()
                            }
                            if (s is State.WebsiteDone && model.claimLaunch()) {
                                startActivity(WebViewHostActivity.intent(this@InstallActivity, s.appId))
                                finish()
                            }
                        }
                        when (s) {
                            State.AskUrl -> AskUrlContent()
                            is State.WebsiteReady -> WebsiteOfferContent(s.site)
                            is State.WebsiteDone -> {
                                Text("Installing…", style = MaterialTheme.typography.titleMedium)
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            State.Loading -> {
                                Text("Install an app", style = MaterialTheme.typography.titleMedium)
                                Text("Checking the app…", style = MaterialTheme.typography.bodyMedium)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(onClick = { finish() }) { Text("Cancel") }
                                }
                            }
                            is State.Downloading -> {
                                Text("Installing…", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Downloading ${DeftPackage.formatSize(s.doneBytes)} of ${DeftPackage.formatSize(s.totalBytes)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                LinearProgressIndicator(
                                    progress = { if (s.totalBytes > 0) (s.doneBytes.toFloat() / s.totalBytes).coerceIn(0f, 1f) else 0f },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(onClick = { finish() }) { Text("Cancel") }
                                }
                            }
                            State.Finishing, is State.Done -> {
                                Text("Installing…", style = MaterialTheme.typography.titleMedium)
                                Text("Checking the app…", style = MaterialTheme.typography.bodyMedium)
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            is State.Error -> {
                                Text("Can't install this app", style = MaterialTheme.typography.titleMedium)
                                Text(s.text, style = MaterialTheme.typography.bodyMedium)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    Button(onClick = { finish() }) { Text("Close") }
                                }
                            }
                            is State.Refused -> InstallRefusedContent(s.text) { finish() }
                            is State.Ready -> OfferContent(s.offer)
                        }
                    }
                }
            }
        }
        val link = intent?.dataString.orEmpty()
        if (link.isBlank()) model.askUrl() else model.start(applicationContext, link)
    }

    @androidx.compose.runtime.Composable
    private fun AskUrlContent() {
        var text by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        Text("Add a website", style = MaterialTheme.typography.titleMedium)
        Text("Any https site installs as an app. It runs from its own address, with its own storage.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = text,
            onValueChange = { text = it; error = null },
            singleLine = true,
            label = { Text("Web address") },
            placeholder = { Text("example.com") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { error = submitUrl(text) }),
            modifier = Modifier.fillMaxWidth(),
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { finish() }) { Text("Cancel") }
            Button(onClick = { error = submitUrl(text) }) { Text("Continue") }
        }
    }

    /** Null when the install started, else what is wrong with the address. */
    private fun submitUrl(text: String): String? {
        val url = runCatching { InstallLink.websiteInput(text) }.getOrElse { return it.message ?: "not a web address" }
        model.restart(applicationContext, url)
        return null
    }

    @androidx.compose.runtime.Composable
    private fun WebsiteOfferContent(o: SiteOffer) {
        val app = o.offer.app
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            o.icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(48.dp)) }
            Column {
                Text(app.name, style = MaterialTheme.typography.titleMedium)
                Text("From ${o.host}", style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(if (app.manifestUrl != null) "Web app" else "Website (no web app manifest)", style = MaterialTheme.typography.bodyMedium)
        if (o.caps.isNotEmpty()) {
            Text("Wants to use", style = MaterialTheme.typography.labelLarge)
            o.caps.forEach {
                Column {
                    Text(it.title, style = MaterialTheme.typography.bodyMedium)
                    if (it.reason.isNotBlank()) Text(it.reason, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text("Installing grants nothing. Deft asks before the site gets any permission.", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { finish() }) { Text("Cancel") }
            Button(onClick = { model.installWebsite(applicationContext) }) { Text("Install") }
        }
    }

    @androidx.compose.runtime.Composable
    private fun OfferContent(o: Offer) {
        val prepared = o.prepared
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            o.icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(48.dp)) }
            Column {
                Text(o.name, style = MaterialTheme.typography.titleMedium)
                Text("From ${o.host}", style = MaterialTheme.typography.bodySmall)
            }
        }
        // Signed: updates must carry the same key, so a new owner of the domain can't push code.
        Text(
            if (o.fingerprint != null) "Signed · key ${o.fingerprint}" else "Not signed",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            if (prepared.update) "Update: ${o.installedVersion ?: "?"} → ${prepared.verified.version}" else "New app",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "${DeftPackage.formatSize(o.totalBytes)} · ${o.fileCount} file${if (o.fileCount == 1) "" else "s"}",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (o.caps.isEmpty()) {
            Text("Asks for no permissions", style = MaterialTheme.typography.bodyMedium)
        } else {
            Text("Wants to use", style = MaterialTheme.typography.labelLarge)
            o.caps.forEach {
                Column {
                    Text(it.title, style = MaterialTheme.typography.bodyMedium)
                    if (it.reason.isNotBlank()) Text(it.reason, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text(
            if (o.network.isEmpty()) "No network access" else "Network: " + o.network.joinToString(", "),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("Installing grants nothing. Deft asks before the app gets any permission.", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { finish() }) { Text("Cancel") }
            Button(onClick = { model.install(applicationContext) }) { Text(if (prepared.update) "Update" else "Install") }
        }
    }

    /**
     * The whole install. Both phases run in [viewModelScope], not the activity's scope, so rotating
     * the phone neither refetches nor cancels a running install; a recreated activity reads the same
     * [state]. Closing the sheet clears the ViewModel, which cancels the work; the coroutine's own
     * `finally` then deletes the staging folder, after any blocking commit has returned. Nothing else
     * deletes it, because a delete that overlapped the swap could leave a half-deleted folder as the live app.
     */
    // Public: the default ViewModelProvider factory creates it by reflection, which a private class blocks.
    internal class InstallModel : ViewModel() {
        var state by mutableStateOf<State>(State.Loading)
        private var started = false
        private var launched = false
        private var site: SiteDownload.Site? = null

        /** True once the staged folder has been moved into place; nothing is left to delete then. */
        @Volatile private var committed = false

        /** True the first time it is asked, so the finished app opens once however often the activity is recreated. */
        fun claimLaunch(): Boolean {
            if (launched) return false
            launched = true
            return true
        }

        fun askUrl() {
            if (!started) state = State.AskUrl
        }

        /** The address typed in [State.AskUrl]. */
        fun restart(context: Context, link: String) {
            if (state != State.AskUrl) return
            started = false
            state = State.Loading
            start(context, link)
        }

        fun start(context: Context, link: String) {
            if (started) return
            started = true
            // The model outlives the activity; never keep the activity's context in it.
            val app = context.applicationContext
            viewModelScope.launch {
                state = try {
                    withContext(Dispatchers.IO) { loadAny(app, link) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: InstallGate.InstallRefusedException) {
                    State.Refused(e.message.orEmpty())
                } catch (e: Exception) {
                    State.Error(describeInstallError(e))
                }
            }
        }

        private var website: WebsiteApps.Offer? = null

        /**
         * A Deft package when the site has a `deft-package.json`, else a website. A plain https address the user typed
         * or tapped goes straight to the website path.
         */
        private fun loadAny(context: Context, link: String): State {
            val src = InstallLink.source(link, allowLocalHttp = BuildConfig.DEBUG)
            val plain = link.trim().let { it.startsWith("https://", true) || it.startsWith("http://", true) } &&
                !link.contains("deft.fyi/i", ignoreCase = true)
            if (!plain) {
                try {
                    return State.Ready(load(context, "deft://install?src=" + java.net.URLEncoder.encode(src, "UTF-8")))
                } catch (e: Exception) {
                    if (e is InstallGate.InstallRefusedException || !notAPackage(e)) throw e
                }
            }
            return State.WebsiteReady(loadWebsite(src))
        }

        /** The site has no Deft package listing (missing, or an HTML page in its place). */
        private fun notAPackage(e: Exception): Boolean =
            e is SiteDownload.MissingFile || e.message.orEmpty().contains(DeftPackage.PACKAGE_FILE)

        private fun loadWebsite(address: String): SiteOffer {
            val offer = WebsiteApps.inspect(address)
            if (offer.unknownCaps.isNotEmpty()) throw InstallGate.InstallRefusedException(offer.app.name, offer.unknownCaps)
            website = offer
            val caps = offer.app.deft?.capabilities.orEmpty().mapNotNull { d ->
                Capability.fromId(d.id)?.let { Cap(it.title, d.reason) }
            }
            val icon = offer.icon?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
            return SiteOffer(offer, icon, offer.app.origin.substringAfter("://"), caps)
        }

        fun installWebsite(context: Context) {
            val offer = website ?: return
            if (state !is State.WebsiteReady) return
            val app = context.applicationContext
            state = State.Loading
            viewModelScope.launch {
                state = try {
                    State.WebsiteDone(WebsiteApps.install(app, DeftApp.instance.repository, offer))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    State.Error(describeInstallError(e))
                }
            }
        }

        /** Phase 1: listing, manifest and icon, and the pin rules, so a refused update fails before any download. */
        private fun load(context: Context, link: String): Offer {
            val base = InstallLink.parse(link, allowLocalHttp = BuildConfig.DEBUG)
            val myApps = DeftApp.instance.myApps
            val found = SiteDownload.inspect(
                base,
                allowLocalHttp = BuildConfig.DEBUG,
                usableBytes = context.filesDir.usableSpace,
                existingBytes = { id -> runCatching { myApps.installedFootprint(myApps.slugFor(id)) }.getOrDefault(0L) },
            )
            // An app that declares a capability this build lacks is refused before anything downloads.
            InstallGate.require(String(found.verified.manifest, Charsets.UTF_8), found.verified.parsed.name)
            val prepared = myApps.prepareInstall(found.verified, found.site)
            site = found
            val verified = found.verified
            val parsed = verified.parsed
            val caps = parsed.capabilities.map { (cap, reason) -> Cap(cap.title, reason) }
            val icon = verified.icon
                ?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
            return Offer(
                prepared = prepared,
                name = parsed.name,
                icon = icon,
                host = found.base.host,
                fingerprint = verified.publicKey?.let { fingerprint(it) },
                installedVersion = if (prepared.update) myApps.acceptedVersion(prepared.slug) else null,
                caps = caps,
                network = parsed.network,
                fileCount = verified.entries.size,
                totalBytes = verified.totalBytes,
            )
        }

        /** Phase 2: download to a staging folder, lint it, then swap it in. */
        fun install(context: Context) {
            val offer = (state as? State.Ready)?.offer ?: return
            val found = site ?: return
            val app = context.applicationContext
            val myApps = DeftApp.instance.myApps
            val stagingRoot = File(app.filesDir, "deft/staging")
            val dir = File(stagingRoot, "download-${System.nanoTime()}")
            state = State.Downloading(0, offer.totalBytes)
            viewModelScope.launch {
                try {
                    val slug = withContext(Dispatchers.IO) {
                        DeftPackage.deleteStaleDownloads(stagingRoot)
                        var lastUpdate = 0L
                        SiteDownload.stage(found, dir, allowLocalHttp = BuildConfig.DEBUG) { done ->
                            // Blocking reads don't see cancellation on their own; this is where a closed sheet stops the download.
                            ensureActive()
                            val now = System.nanoTime()
                            if (now - lastUpdate > 100_000_000L || done >= offer.totalBytes) {
                                lastUpdate = now
                                state = State.Downloading(done, offer.totalBytes)
                            }
                        }
                        state = State.Finishing
                        val lint = PackageInstaller.lint(app, dir, found.verified)
                        if (lint.errors.isNotEmpty()) throw IllegalArgumentException(PackageInstaller.errorText(lint.errors))
                        // The commit can't be interrupted, so a Cancel tapped during lint has to stop here, not install.
                        ensureActive()
                        myApps.commitInstall(offer.prepared, dir).also { committed = true }
                    }
                    state = State.Done(slug)
                } catch (e: CancellationException) {
                    // A rotation never gets here (this scope outlives the activity); a closed sheet does, and that is not an error.
                    throw e
                } catch (e: Exception) {
                    state = State.Error(describeInstallError(e))
                } finally {
                    if (!committed) withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
                }
            }
        }
    }
}

private fun fingerprint(publicKey: String): String {
    val raw = runCatching { Base64.getDecoder().decode(publicKey) }.getOrDefault(publicKey.toByteArray())
    return MessageDigest.getInstance("SHA-256").digest(raw).toHex().take(8)
}

private fun describeInstallError(e: Exception): String {
    val msg = e.message.orEmpty()
    return when {
        msg.startsWith("wrong key on update") -> "This update is signed by a different author than the app you have. It was not installed."
        msg.startsWith("unsigned update to a signed app") -> "The app you have is signed, but this update isn't. It was not installed."
        msg.contains("was installed from") -> "You have this app from another site. ($msg)"
        msg.startsWith("downgrade rejected") -> "This is an older version than the one you have ($msg)."
        msg.isBlank() -> "Something went wrong (${e.javaClass.simpleName})."
        else -> msg
    }
}
