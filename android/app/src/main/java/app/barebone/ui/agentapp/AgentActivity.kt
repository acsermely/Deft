package app.barebone.ui.agentapp

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.barebone.BareboneApp
import app.barebone.agent.AgentKeyStore
import app.barebone.agent.AgentSession
import app.barebone.ui.OverlayGuard
import app.barebone.ui.agent.PreviewLink
import app.barebone.ui.settings.SettingsBridge
import app.barebone.ui.theme.AppBareboneTheme
import app.barebone.ui.theme.applyBareboneChrome
import app.barebone.ui.theme.applyBareboneTheme
import app.barebone.ui.workspace.WorkspaceLaunchActivity
import app.barebone.webview.BareboneWebViewConfig
import app.barebone.workspace.MyAppsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/**
 * Barebone agent: the agent's screen. A web page bundled in the APK (`assets/agent-app/`, served by
 * [AgentPathHandler]) is the UI; the engine ([AgentSession], the harness, tools, the OpenRouter client, the key
 * store) stays native and unchanged. The page talks to this activity only through [AgentBridge] over the `bbAgent`
 * message channel, and is pushed its state as events ([AgentStateJson]). The live preview of the app being built is
 * a native WebView with that app's own bridge, so it is hosted here over the page ([AgentPreviewScreen]).
 *
 * It runs in its own task (like Settings), opens from the home screen's agent bar and from the agent's
 * notifications, and while it is started the selected tab's session counts as looked at ([AgentSession.setScreenShown]).
 *
 * DEVICE-UNCHECKED (agent-app): on a phone check that (1) the bar's "Build something...", the mic and a swipe up from
 * the dock open the agent, the first two with the keyboard / listening; (2) a notification opens the session it is
 * about and the unread dot and notification go; (3) Send, Stop, Apply, a question and a consent card work and the
 * keyboard does not cover the composer (gesture navigation, cut-out, landscape); (4) Photos and Files add chips, the
 * microphone asks once and the dictated text lands in the draft; (5) Preview opens over the page (also when the agent
 * calls apps.preview), the ask banner works and Back returns to the chat; (6) Home then Recents brings the same page
 * back, also after the page was released under memory pressure.
 */
class AgentActivity : ComponentActivity(), AgentHost {
    private lateinit var webView: WebView
    private lateinit var root: FrameLayout
    private lateinit var previewView: ComposeView
    private lateinit var assets: WebViewAssetLoader

    private val preview = AgentPreviewController()
    private val voice by lazy { AgentVoice(this) }
    private val model by lazy { AgentUiModel(preview, voice) }
    private val bridge = AgentBridge(this)

    /** When the window last left the screen; [onTrimMemory] only releases a page hidden for a while. */
    private var stoppedAt = 0L

    /** The page was released under memory pressure; [onStart] rebuilds it at this URL. */
    private var releasedUrl: String? = null

    /** The page's channel back to us; replaced whenever the page (re)loads and sends its first message. */
    @Volatile private var replyProxy: JavaScriptReplyProxy? = null

    // What the page was last sent (main thread only), so a change sends only what changed.
    /** What the page holds and what to send it next; see [AgentPageSync]. Reset when a new page connects. */
    private val sync = AgentPageSync(AgentThumbs::url)
    private val trigger = Channel<Unit>(Channel.CONFLATED)

    // Opened from a notification, the bar or a swipe: done once the page has connected.
    private var wantFocus = false
    private var wantListen = false

    private var pendingPick: CompletableDeferred<ActivityResult>? = null
    private var pendingFiles: CompletableDeferred<ActivityResult>? = null
    private var pendingVoiceTab: String? = null

    private val pickLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { pendingPick?.complete(it) }
    private val filesAccessLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { pendingFiles?.complete(it) }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val tab = pendingVoiceTab
        pendingVoiceTab = null
        if (granted && tab != null) voice.begin(tab) else voice.fail("Microphone permission is required to dictate.")
    }

    // Barebone's own POST_NOTIFICATIONS is otherwise only asked for a web app that needs it, so on Android 13+ the
    // agent's "Finished" / "Needs your approval" notifications were dropped silently.
    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshNotifications() }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OverlayGuard.protect(this)
        enableEdgeToEdge()
        setTaskDescription(ActivityManager.TaskDescription("Barebone agent"))
        if (BareboneWebViewConfig.isTooOld(this) || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            Toast.makeText(this, "The agent needs a newer Android System WebView.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        applyBareboneChrome(BareboneApp.instance.configStore.config.value)
        assets = AgentPathHandler.loader()

        // The page gets the system bars, cut-out and keyboard as padding of its container: the WebView only reports
        // env(safe-area-inset-*) for a cut-out, never for the bars, so padding is the one rule that holds everywhere.
        root = FrameLayout(this)
        root.setBackgroundColor(Color.TRANSPARENT)
        webView = buildWebView()
        previewView = ComposeView(this).apply {
            visibility = android.view.View.GONE
            setContent { AppBareboneTheme { PreviewContent() } }
        }
        root.addView(previewView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
            val bars: Insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        preview.isOpen -> preview.close()
                        webView.canGoBack() -> webView.goBack()
                        else -> finish()
                    }
                }
            },
        )

        if (savedInstanceState == null) takeIntent(intent)
        val restored = savedInstanceState?.let { webView.restoreState(it) } != null
        if (!restored) webView.loadUrl(URL)
        watch()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(): WebView {
        val view = WebView(this)
        view.setBackgroundColor(BareboneApp.instance.configStore.config.value.colors.background.toArgb())
        BareboneWebViewConfig.apply(view, geolocation = false)
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.webViewClient = client(assets)
        WebViewCompat.addWebMessageListener(view, CHANNEL, setOf(AgentPathHandler.ORIGIN)) { _, message, sourceOrigin, isMainFrame, proxy ->
            // Only our own page in the main frame; anything else (an iframe, another origin) is ignored.
            if (!isMainFrame || sourceOrigin.toString() != AgentPathHandler.ORIGIN) return@addWebMessageListener
            onPageMessage(message, proxy)
        }
        root.addView(view, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return view
    }

    private fun destroyWebView(view: WebView) {
        replyProxy = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    private fun client(assets: WebViewAssetLoader) = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            assets.shouldInterceptRequest(request.url)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // Only the agent origin loads here; a link to anywhere else is dropped (the page uses `open.url`).
            val uri = request.url
            return !(uri.scheme == "https" && uri.host == AgentPathHandler.HOST)
        }
    }

    // ---- lifecycle ----

    override fun onStart() {
        super.onStart()
        AgentSession.setScreenShown(true)
        refreshNotifications()
        refreshWorkspaces()
        val url = releasedUrl ?: return
        // Released while hidden (see onTrimMemory): rebuild the page.
        releasedUrl = null
        webView = buildWebView()
        webView.loadUrl(url)
    }

    override fun onStop() {
        stoppedAt = SystemClock.elapsedRealtime()
        voice.cancel()
        AgentSession.setScreenShown(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // WebView.pauseTimers is process-wide: a web app that went to the background last paused them for this page too,
        // which left it black until reopened. Counting as a host keeps timers running while this page is in front.
        app.barebone.webview.WebViewHostRuntime.hostResumed()
        if (::webView.isInitialized && releasedUrl == null) webView.onResume()
    }

    override fun onPause() {
        if (::webView.isInitialized && releasedUrl == null) webView.onPause()
        app.barebone.webview.WebViewHostRuntime.hostPaused()
        super.onPause()
    }

    /**
     * Like Settings and hidden web apps: a page hidden for a while gives its WebView up under memory pressure (the
     * launcher shares this process, and a heavy hidden page makes the system swap Home out sooner). Not while a turn
     * is running or the preview is open: the session shows no progress for the user to lose, but the preview's own
     * WebView would go with the page. The drafts, staged files and the conversation are native, so nothing is lost.
     * DEVICE-UNCHECKED (agent-app): on a phone short of memory, hide the agent for over 30 s with a draft typed, open
     * a few heavy apps, return through Recents: the page is rebuilt with the draft, chips and conversation.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val pressure = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (!pressure || releasedUrl != null || !::webView.isInitialized) return
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (SystemClock.elapsedRealtime() - stoppedAt < TRIM_AFTER_HIDDEN_MS) return
        if (preview.isOpen || AgentSession.tabs.value.any { it.busy }) return
        destroyWebView(webView)
        releasedUrl = URL
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeIntent(intent)
        // Already talking to a page: do what the intent asks now.
        if (replyProxy != null) afterConnect()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized && releasedUrl == null) webView.saveState(outState)
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            if (releasedUrl == null) destroyWebView(webView)
            voice.destroy()
        }
        super.onDestroy()
    }

    /** What the intent asks: a workspace or session to show, the keyboard, or listening. Extras are used up. */
    private fun takeIntent(intent: Intent) {
        intent.getStringExtra(EXTRA_WORKSPACE)?.let { raw ->
            runCatching {
                val slug = MyAppsStore.requireSlug(raw)
                if (BareboneApp.instance.myApps.hasProject(slug)) AgentSession.open(slug, select = true)
            }
        }
        // A notification names a session (or a tab); select() takes either and reopens the workspace tab if it was closed.
        intent.getStringExtra(EXTRA_SESSION)?.takeIf { it.isNotBlank() }?.let { AgentSession.select(it) }
        if (intent.getBooleanExtra(EXTRA_FOCUS, false)) wantFocus = true
        if (intent.getBooleanExtra(EXTRA_LISTEN, false)) wantListen = true
        intent.removeExtra(EXTRA_WORKSPACE)
        intent.removeExtra(EXTRA_SESSION)
        intent.removeExtra(EXTRA_FOCUS)
        intent.removeExtra(EXTRA_LISTEN)
    }

    // ---- the page ----

    private fun onPageMessage(message: WebMessageCompat, proxy: JavaScriptReplyProxy) {
        val first = replyProxy !== proxy
        replyProxy = proxy
        if (first) {
            // A new page (first load, reload, rebuild) holds nothing: it gets everything.
            sync.reset()
        }
        val request = SettingsBridge.parseRequest(message.data)
        if (request == null) {
            if (first) trigger.trySend(Unit)
            return
        }
        lifecycleScope.launch {
            val outcome = bridge.call(request.method, request.params)
            post(SettingsBridge.reply(request.id, outcome))
            if (first) {
                trigger.trySend(Unit)
                afterConnect()
            }
        }
    }

    private fun post(json: String) {
        runCatching { replyProxy?.postMessage(json) }
    }

    /** The page is up: the keyboard or listening the opener asked for. */
    private fun afterConnect() {
        val focus = wantFocus
        val listen = wantListen
        wantFocus = false
        wantListen = false
        if (!focus && !listen) return
        lifecycleScope.launch {
            delay(AFTER_CONNECT_MS)
            val tab = AgentSession.tabs.value.firstOrNull { it.id == AgentSession.selectedId.value }
            if (listen) {
                // The mic: listening, not the keyboard (the sheet's autoListen won over autoFocus).
                if (tab != null && !tab.empty && !tab.busy && !tab.pending && model.signedIn.value) voiceStart(tab.id)
            } else {
                post(AgentStateJson.event("focus"))
                // A page cannot raise the keyboard on its own focus() without a tap, so ask for it here.
                webView.requestFocus()
                getSystemService(InputMethodManager::class.java)?.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    // ---- pushing state ----

    private fun watch() {
        val app = BareboneApp.instance
        // One loop turns any change into at most one push per PUSH_GAP_MS: leading edge at once (a streamed token shows
        // as it arrives), the rest conflated into the next. A debounce would starve while text streams.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Not reset: a page that survived the stop (it is only released under memory pressure, and then it is
                // a new page) still holds what it was sent, so only what changed meanwhile goes out.
                trigger.trySend(Unit)
                val feed = launch { model.changes().collect { trigger.trySend(Unit) } }
                val loop = launch {
                    for (ignored in trigger) {
                        push()
                        delay(PUSH_GAP_MS)
                    }
                }
                feed.join()
                loop.join()
            }
        }
        lifecycleScope.launch {
            AgentKeyStore.changes.collect {
                model.signedIn.value = withContext(Dispatchers.IO) { AgentKeyStore.get(this@AgentActivity) != null }
                model.keyKnown.value = true
            }
        }
        lifecycleScope.launch {
            app.configStore.config.drop(1).collect { cfg ->
                applyBareboneChrome(cfg)
                if (releasedUrl == null) webView.applyBareboneTheme(cfg.colors)
            }
        }
        // The workspaces lists change when a tab opens, closes or is renamed, and when a turn ends (the agent may have
        // created apps). Not on every streamed token.
        lifecycleScope.launch {
            AgentSession.tabs
                .map { tabs -> tabs.map { Triple(it.id, it.title, it.busy) } }
                .distinctUntilChanged()
                .collect { refreshWorkspaces() }
        }
        // Dictation belongs to one composer: another tab, or a turn that starts, ends it.
        lifecycleScope.launch {
            combine(AgentSession.tabs, AgentSession.selectedId) { tabs, id ->
                val tab = tabs.firstOrNull { it.id == id }
                id to (tab?.busy == true || tab?.pending == true)
            }.distinctUntilChanged().collect {
                voice.cancel()
                voice.clearError()
            }
        }
        // Preview: the user's button, the agent's apps.preview / apps.eval, and the tab it belongs to.
        val slugFlow = combine(AgentSession.tabs, AgentSession.selectedId) { tabs, id ->
            AgentUiModel.previewSlugOf(tabs.firstOrNull { it.id == id }?.workspaceId)
        }.distinctUntilChanged()
        lifecycleScope.launch {
            combine(AgentSession.selectedId, slugFlow) { id, slug -> id to slug }.collect { preview.reset() }
        }
        lifecycleScope.launch {
            // panelSlug is what apps.preview checks to know the agent screen can show this app.
            var shown: String? = null
            slugFlow.collect { slug ->
                PreviewLink.panelGone(shown)
                PreviewLink.panelShows(slug)
                shown = slug
            }
        }
        lifecycleScope.launch {
            combine(PreviewLink.openRequest, slugFlow) { request, slug -> request to slug }.collect { (request, slug) ->
                if (request != null && preview.agentRequest(request, slug)) {
                    PreviewLink.cancelOpen(request)
                    voice.cancel()
                }
            }
        }
        // A preview the agent opened slides back to the chat when the harness hands it back; one the user opened stays.
        // DEVICE-UNCHECKED (agent-app): with three apps.eval calls in one reply, and with apps.eval, files.read,
        // apps.eval, the Preview opens once (or closes and returns) and every call gets a result; it closes when the
        // agent answers; one opened by hand before the calls stays open after them.
        lifecycleScope.launch {
            combine(PreviewLink.agentHeld, preview.state, slugFlow) { held, _, slug -> held to slug }
                .collect { (held, slug) -> preview.agentHeldChanged(held, slug) }
        }
        lifecycleScope.launch {
            preview.state.map { it.open }.distinctUntilChanged().collect { open ->
                previewView.visibility = if (open && currentPreviewSlug() != null) android.view.View.VISIBLE else android.view.View.GONE
                if (open) {
                    voice.cancel()
                    WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
                }
            }
        }
        lifecycleScope.launch {
            // The selected tab losing its app closes the view too.
            slugFlow.collect { slug -> if (slug == null) previewView.visibility = android.view.View.GONE }
        }
    }

    private fun currentPreviewSlug(): String? {
        val tabs = AgentSession.tabs.value
        return AgentUiModel.previewSlugOf(tabs.firstOrNull { it.id == AgentSession.selectedId.value }?.workspaceId)
    }

    /** One push: reads everything, decides what changed, builds the JSON off the main thread, posts it. */
    private suspend fun push() {
        // Not before the key store was read: the page would flash the sign-in screen for a signed-in user.
        if (replyProxy == null || releasedUrl != null || !model.keyKnown.value) return
        val ui = model.read()
        val events = sync.plan(ui)
        if (events.isEmpty()) return
        // JSON (and any thumbnail encoding) off the main thread; the plan itself, which moves the sync state, was made here.
        val json = withContext(Dispatchers.Default) { events.map { it() } }
        json.forEach { post(it) }
    }

    private fun refreshWorkspaces() {
        lifecycleScope.launch { model.workspaces.value = AgentWorkspaces.view(this@AgentActivity) }
    }

    private fun refreshNotifications() {
        model.notificationsAllowed.value = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    // ---- the preview, over the page ----

    @androidx.compose.runtime.Composable
    private fun PreviewContent() {
        val shown by preview.state.collectAsState()
        val tabs by AgentSession.tabs.collectAsState()
        val selectedId by AgentSession.selectedId.collectAsState()
        val tab = tabs.firstOrNull { it.id == selectedId } ?: tabs.firstOrNull()
        val slug = AgentUiModel.previewSlugOf(tab?.workspaceId)
        if (shown.open && slug != null) {
            androidx.compose.runtime.key(slug) {
                AgentPreviewScreen(
                    slug = slug,
                    title = tab?.title.orEmpty(),
                    onBack = { preview.close() },
                    onOpenApp = { startActivity(WorkspaceLaunchActivity.intent(this, slug)) },
                    onClose = { finish() },
                )
            }
        }
    }

    // ---- AgentHost ----

    override val context: Context get() = this

    override suspend fun pick(kind: String, room: Int): List<Uri> {
        if (pendingPick != null) throw SettingsBridge.Failure("unavailable", "A picker is already open")
        val done = CompletableDeferred<ActivityResult>()
        pendingPick = done
        try {
            val intent: Intent
            val parse: (ActivityResult) -> List<Uri>
            if (kind == "photos") {
                // System photo picker: all images on the phone, no permission needed. The multi-select contract needs
                // maxItems >= 2, so a single free slot uses the single-select one.
                val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                if (room <= 1) {
                    val c = ActivityResultContracts.PickVisualMedia()
                    intent = c.createIntent(this, request)
                    parse = { r -> c.parseResult(r.resultCode, r.data)?.let { listOf(it) }.orEmpty() }
                } else {
                    val c = ActivityResultContracts.PickMultipleVisualMedia(room)
                    intent = c.createIntent(this, request)
                    parse = { r -> c.parseResult(r.resultCode, r.data) }
                }
            } else {
                // File manager (Storage Access Framework): images, PDFs and text files, each classified when loaded.
                val c = ActivityResultContracts.OpenMultipleDocuments()
                intent = c.createIntent(this, arrayOf("*/*"))
                parse = { r -> c.parseResult(r.resultCode, r.data) }
            }
            pickLauncher.launch(intent)
            return parse(done.await())
        } finally {
            pendingPick = null
        }
    }

    override suspend fun requestAllFilesAccess(): Boolean {
        val folders = app.barebone.flavor.FlavorFeatures.sharedFolders ?: return false
        // Android hides the files of folders this install did not create; only All files access shows them.
        val done = CompletableDeferred<ActivityResult>()
        pendingFiles = done
        try {
            filesAccessLauncher.launch(folders.allFilesAccessIntent(this))
            done.await()
        } finally {
            pendingFiles = null
        }
        refreshWorkspaces()
        return folders.canRead()
    }

    override fun voiceStart(tabId: String) {
        voice.clearError()
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            voice.begin(tabId)
        } else {
            pendingVoiceTab = tabId
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun voiceStop() {
        if (voice.listening.value) voice.stop()
    }

    override fun voiceCancel() = voice.cancel()

    override fun askNotifications() {
        if (Build.VERSION.SDK_INT < 33 || notifyAsked) return
        notifyAsked = true
        if (!model.notificationsAllowed.value) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun previewOpen(slug: String) {
        preview.userOpen(currentPreviewSlug()?.takeIf { it == slug })
    }

    override fun previewClose() = preview.close()

    override fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    override fun onPageDraft(tabId: String, text: String) {
        sync.pageDraft(tabId, text)
    }

    override suspend fun snapshot(): JsonObject {
        withTimeoutOrNull(KEY_WAIT_MS) { model.keyKnown.first { it } }
        val ui = model.read()
        // The page has this now: what follows is measured from it.
        val build = sync.snapshot(ui)
        return withContext(Dispatchers.Default) { build() }
    }

    companion object {
        /** The message channel's JS name; the page sees `window.bbAgent`. */
        const val CHANNEL = "bbAgent"
        const val EXTRA_SESSION = "session"
        const val EXTRA_WORKSPACE = "workspace"
        const val EXTRA_FOCUS = "focus"
        const val EXTRA_LISTEN = "listen"

        private const val URL = "${AgentPathHandler.ORIGIN}/index.html"
        private const val PUSH_GAP_MS = 50L
        private const val AFTER_CONNECT_MS = 150L
        private const val KEY_WAIT_MS = 2_000L

        /** A page must have been off screen this long before low memory releases it (same as web apps and Settings). */
        private const val TRIM_AFTER_HIDDEN_MS = 30_000L

        /** Once per process, so a denial is not asked again on every send. */
        private var notifyAsked = false

        /**
         * [sessionId] opens that session (or tab, or workspace slug: what [AgentSession.select] takes); [workspace]
         * opens and shows that app's tab; [focus] raises the keyboard once the page is up; [listen] starts dictation.
         */
        fun intent(
            context: Context,
            sessionId: String? = null,
            focus: Boolean = false,
            listen: Boolean = false,
            workspace: String? = null,
        ): Intent = Intent(context, AgentActivity::class.java).apply {
            if (sessionId != null) putExtra(EXTRA_SESSION, sessionId)
            if (workspace != null) putExtra(EXTRA_WORKSPACE, workspace)
            if (focus) putExtra(EXTRA_FOCUS, true)
            if (listen) putExtra(EXTRA_LISTEN, true)
        }
    }
}
