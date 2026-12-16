package app.deft.ui.home

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import app.deft.DeftApp
import app.deft.agent.AgentKeyStore
import app.deft.agent.AgentSession
import app.deft.bridge.BridgeService
import app.deft.data.declaredCapabilities
import app.deft.ui.agent.HomeAgentOverlay
import app.deft.ui.consent.ConsentActivity
import app.deft.ui.dashboard.DashboardActivity
import app.deft.ui.host.WebViewHostActivity
import app.deft.ui.install.InstallActivity
import app.deft.ui.theme.AppDeftTheme
import app.deft.ui.theme.LocalDeftConfig
import app.deft.ui.workspace.WorkspaceLaunchActivity
import app.deft.workspace.AppDeps
import app.deft.workspace.BundledApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The home screen: one native list of every app (installed websites and samples, apps made with the agent, Android
 * apps) with a search field, the bridge's widget cards, and the ways out (agent, dashboard, "Add website", Android
 * settings). Colours come from the launcher theme (theme.toml through [AppDeftTheme]); there is nothing else to set up.
 */
class HomeActivity : ComponentActivity() {
    private val homeReset = MutableStateFlow(0)
    private val openAgent = MutableStateFlow(false)
    private var reopenAgent = false

    override fun onStart() {
        super.onStart()
        AgentSession.setHomeShown(true)
        // Each open of Deft while another app is the home app asks again; Not now only skips this open.
        if (app.deft.ui.setup.OpenTracker.consumeHomeOpen() && app.deft.ui.setup.SetupActivity.needed(this)) {
            startActivity(Intent(this, app.deft.ui.setup.SetupActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        app.deft.bridge.StepStore.get(this).setHomeVisible(true)
    }

    override fun onPause() {
        super.onPause()
        app.deft.bridge.StepStore.get(this).setHomeVisible(false)
    }

    override fun onStop() {
        super.onStop()
        AgentSession.setHomeShown(false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_REOPEN_AGENT, reopenAgent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeAgentIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) homeReset.value += 1
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reopenAgent = savedInstanceState?.getBoolean(STATE_REOPEN_AGENT, false) ?: false
        consumeAgentIntent(intent)
        enableEdgeToEdge()
        NativeDrawer.warm(this)
        setContent { AppDeftTheme { Home() } }
        window.decorView.post { BridgeService.start(this) }
    }

    @Composable
    private fun Home() {
        val cfg = LocalDeftConfig.current
        val repo = DeftApp.instance.repository
        val light = cfg.colors.mode.equals("light", ignoreCase = true)
        LaunchedEffect(light) {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        val apps by repo.observeApps().collectAsState(initial = emptyList())
        val nativeApps by NativeDrawer.apps.collectAsState()
        var query by remember { mutableStateOf("") }
        var agentOpen by remember { mutableStateOf(false) }
        var agentFocusInput by remember { mutableStateOf(false) }
        var hasApiKey by remember { mutableStateOf(AgentKeyStore.get(this) != null) }
        val keyChanges by AgentKeyStore.changes.collectAsState()
        LaunchedEffect(keyChanges) { hasApiKey = AgentKeyStore.get(this@HomeActivity) != null }
        val scope = rememberCoroutineScope()
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val listState = rememberLazyListState()
        val reveal = remember { Animatable(0f) }
        var sheetPx by remember { mutableFloatStateOf(1f) }
        val springIn = remember { spring<Float>(dampingRatio = 0.86f, stiffness = 380f) }
        val springOut = remember { spring<Float>(dampingRatio = 0.9f, stiffness = 420f) }

        fun showAgent(focusInput: Boolean = false) {
            focus.clearFocus(true)
            agentFocusInput = focusInput
            AgentSession.setPanelVisible(true)
            agentOpen = true
            scope.launch { reveal.animateTo(1f, springIn) }
        }

        fun hideAgent() {
            reopenAgent = false
            agentFocusInput = false
            AgentSession.setPanelVisible(false)
            agentOpen = false
            scope.launch { reveal.animateTo(0f, springOut) }
        }

        val wantAgent by openAgent.collectAsState()
        LaunchedEffect(wantAgent) {
            if (wantAgent) {
                showAgent()
                openAgent.value = false
            }
        }
        val reset by homeReset.collectAsState()
        LaunchedEffect(reset) {
            if (reset == 0) return@LaunchedEffect
            query = ""
            focus.clearFocus(true)
            keyboard?.hide()
            listState.scrollToItem(0)
            if (reopenAgent) showAgent() else if (agentOpen) hideAgent()
        }
        BackHandler(enabled = agentOpen || query.isNotEmpty()) {
            if (agentOpen) hideAgent() else query = ""
        }

        val sections = remember(apps, nativeApps, query) { HomeList.sections(apps, nativeApps, query) }

        fun open(item: Launchable) {
            focus.clearFocus(true)
            when (item) {
                is Launchable.Web -> openWeb(item, scope)
                is Launchable.Native -> startActivity(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setClassName(item.app.packageName, item.app.activityName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }

        Box(Modifier.fillMaxSize().background(cfg.colors.background)) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = { Text("Search apps") },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, contentDescription = "Clear") }
                            }
                        },
                        shape = RoundedCornerShape(28.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { sections.firstOrNull()?.items?.firstOrNull()?.let(::open) }),
                    )
                    IconButton(onClick = { showAgent(focusInput = true) }) {
                        Icon(Icons.Outlined.AutoAwesome, contentDescription = "Agent")
                    }
                    IconButton(onClick = { startActivity(Intent(this@HomeActivity, DashboardActivity::class.java)) }) {
                        Icon(Icons.Outlined.Tune, contentDescription = "Dashboard")
                    }
                    IconButton(onClick = { startActivity(Intent(Settings.ACTION_SETTINGS)) }) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Android settings")
                    }
                }
                if (query.isBlank()) WidgetRow(modifier = Modifier.fillMaxWidth())
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    for (section in sections) {
                        item(key = "h:" + section.title) {
                            Text(
                                section.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 16.dp, bottom = 4.dp, start = 4.dp),
                            )
                        }
                        items(section.items, key = { it.key }) { item -> AppListRow(item) { open(item) } }
                    }
                    if (sections.isEmpty() && query.isNotBlank()) {
                        item {
                            Text(
                                "No app matches \"${query.trim()}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                    item(key = "add") {
                        TextButton(
                            onClick = { startActivity(Intent(this@HomeActivity, InstallActivity::class.java)) },
                            modifier = Modifier.padding(top = 12.dp),
                        ) { Text("Add website") }
                    }
                }
            }
            if (agentOpen || reveal.value > 0.01f) {
                val scrim = remember { MutableInteractionSource() }
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f * reveal.value))
                            .clickable(interactionSource = scrim, indication = null, onClick = { hideAgent() }),
                    )
                    HomeAgentOverlay(
                        hasKey = hasApiKey,
                        autoFocus = agentFocusInput,
                        onSavedKey = { hasApiKey = true },
                        onClose = { hideAgent() },
                        onOpenPreview = { slug -> startActivity(WorkspaceLaunchActivity.intent(this@HomeActivity, slug)) },
                        reveal = reveal.value,
                        sheetHintPx = sheetPx,
                        onHeaderDragStart = { focus.clearFocus(true); keyboard?.hide() },
                        onHeaderDrag = { dy ->
                            val next = (reveal.value - dy / sheetPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
                            scope.launch { reveal.snapTo(next) }
                        },
                        onHeaderDragEnd = { velocityY ->
                            if (reveal.value < 0.82f || velocityY > 1200f) hideAgent() else scope.launch { reveal.animateTo(1f, springIn) }
                        },
                        onSheetHeight = { h -> if (h > 8f && h != sheetPx) sheetPx = h },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
    }

    /** An app made with the agent opens through its workspace; a bundled sample asks for new capabilities first. */
    private fun openWeb(item: Launchable.Web, scope: kotlinx.coroutines.CoroutineScope) {
        val repo = DeftApp.instance.repository
        val slug = item.app.workspaceSlug
        if (slug != null) {
            startActivity(WorkspaceLaunchActivity.intent(this, slug))
            return
        }
        scope.launch {
            val bundledId = BundledApps.idFromWebAppId(item.app.id)
            if (bundledId != null) {
                val caps = item.app.declaredCapabilities()
                val need = withContext(Dispatchers.IO) { repo.ungrantedCapabilities(item.app.id, caps) }
                val needsDeps = withContext(Dispatchers.IO) { AppDeps.missing(this@HomeActivity, item.app.id, null).isNotEmpty() }
                if (need.isNotEmpty() || needsDeps) {
                    startActivity(
                        ConsentActivity.bundledIntent(
                            this@HomeActivity, bundledId, item.app.name, item.app.startUrl, item.app.origin, need, newCapsOnly = true,
                        ),
                    )
                    return@launch
                }
            }
            startActivity(WebViewHostActivity.intent(this@HomeActivity, item.app.id))
        }
    }

    private fun consumeAgentIntent(intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_OPEN_AGENT, false)) return
        intent.getStringExtra(EXTRA_AGENT_TAB)?.let { AgentSession.select(it) }
        openAgent.value = true
    }

    companion object {
        const val EXTRA_OPEN_AGENT = "openAgent"
        const val EXTRA_AGENT_TAB = "agentTab"
        private const val STATE_REOPEN_AGENT = "reopenAgent"
    }
}
