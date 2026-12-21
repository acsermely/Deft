package app.barebone.ui.settings

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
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
import app.barebone.ui.OverlayGuard
import app.barebone.ui.theme.applyBareboneChrome
import app.barebone.ui.theme.applyBareboneTheme
import app.barebone.webview.BareboneWebViewConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings: a web page bundled in the APK (`assets/settings/`, served by [SettingsPathHandler]) that talks to the app
 * through [SettingsBridge] over the `bbSettings` message channel.
 *
 * It runs in its own task (singleTask with its own affinity in the manifest). As a Compose screen in the home task it
 * sat above the singleTask HomeActivity, so pressing Home cleared it and the user lost their place. Now Home only
 * moves the task to the back and Recents brings it back with the page as it was.
 *
 * DEVICE-UNCHECKED (settings): on a phone check that (1) open Settings > Apps > an app, press Home, return through
 * Recents: Settings and that sub-page are still there; (2) Back walks the sub-pages and then closes Settings, and
 * the next open starts at the top; (3) Sign in on the Agent page opens the sign-in dialog, the browser round trip
 * returns to it and the page shows the signed-in state; (4) with gesture navigation, a camera cut-out and in
 * landscape, no row hides under a bar or the cut-out and the keyboard does not cover a text field in a dialog.
 */
class SettingsActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private lateinit var root: FrameLayout
    private lateinit var assets: WebViewAssetLoader

    /** When the window last left the screen; [onTrimMemory] only releases a page hidden for a while. */
    private var stoppedAt = 0L

    /** The page was released under memory pressure; [onStart] rebuilds it at this URL (its route kept). */
    private var releasedUrl: String? = null
    private val bridge = SettingsBridge { this }

    /** The page's channel back to us; replaced whenever the page (re)loads and sends its first message. */
    @Volatile private var replyProxy: JavaScriptReplyProxy? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OverlayGuard.protect(this)
        enableEdgeToEdge()
        setTaskDescription(ActivityManager.TaskDescription("Settings"))
        if (BareboneWebViewConfig.isTooOld(this) || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            Toast.makeText(this, "Settings needs a newer Android System WebView.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val config = BareboneApp.instance.configStore.config.value
        applyBareboneChrome(config)
        assets = SettingsPathHandler.loader()

        // The page gets the system bars and cut-out as padding of its container: the WebView only reports
        // env(safe-area-inset-*) for a cut-out, never for the bars, so padding is the one rule that holds everywhere.
        root = FrameLayout(this)
        root.setBackgroundColor(Color.TRANSPARENT)
        webView = buildWebView()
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
                    // Each sub-page is a history entry (hash route), so Back walks them, then closes Settings.
                    if (webView.canGoBack()) webView.goBack() else finish()
                }
            },
        )

        val restored = savedInstanceState?.let { webView.restoreState(it) } != null
        if (!restored) webView.loadUrl(urlFor(routeOf(intent)))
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
        WebViewCompat.addWebMessageListener(view, CHANNEL, setOf(SettingsPathHandler.ORIGIN)) { _, message, sourceOrigin, isMainFrame, proxy ->
            // Only our own page in the main frame; anything else (an iframe, another origin) is ignored.
            if (!isMainFrame || sourceOrigin.toString() != SettingsPathHandler.ORIGIN) return@addWebMessageListener
            onPageMessage(message, proxy)
        }
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return view
    }

    private fun destroyWebView(view: WebView) {
        replyProxy = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    override fun onStart() {
        super.onStart()
        val url = releasedUrl ?: return
        // Released while hidden (see onTrimMemory): rebuild the page on the route it was showing.
        releasedUrl = null
        webView = buildWebView()
        webView.loadUrl(url)
    }

    override fun onStop() {
        stoppedAt = SystemClock.elapsedRealtime()
        super.onStop()
    }

    /**
     * Settings stays in Recents in its own task, but it shares the launcher's process: a hidden Settings page
     * holding its WebView makes the system swap the launcher out sooner, and Home gets slow. So, like a hidden web
     * app (WebViewHostActivity.onTrimMemory), a page hidden for a while gives its WebView up under memory pressure.
     * The route is kept; scroll position and anything typed but not applied (the TOML editor) are lost.
     * DEVICE-UNCHECKED (memory): on a phone short of memory, hide Settings on an app's page for over 30 s, open a
     * few heavy apps, return through Recents: the same page shows again, rebuilt.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val pressure = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (!pressure || releasedUrl != null || !::webView.isInitialized) return
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (SystemClock.elapsedRealtime() - stoppedAt < TRIM_AFTER_HIDDEN_MS) return
        val url = webView.url?.takeIf { Uri.parse(it).host == SettingsPathHandler.HOST } ?: urlFor(null)
        destroyWebView(webView)
        releasedUrl = url
    }

    private fun client(assets: WebViewAssetLoader) = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            assets.shouldInterceptRequest(request.url)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // Only the settings origin loads here; a link to anywhere else is dropped (the page uses `open.url`).
            val uri = request.url
            return !(uri.scheme == "https" && uri.host == SettingsPathHandler.HOST)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val route = routeOf(intent) ?: return
        // A released page is rebuilt in onStart; open it on the asked route.
        releasedUrl?.let { releasedUrl = urlFor(route); return }
        // JSON-quoted, so no route can break out of the string.
        webView.evaluateJavascript("location.hash = ${kotlinx.serialization.json.JsonPrimitive("#/$route")}", null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized && releasedUrl == null) webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        // WebView.pauseTimers is process-wide: a web app that went to the background last paused them for this page too,
        // which left it black until reopened. Counting as a host keeps timers running while this page is in front.
        app.barebone.webview.WebViewHostRuntime.hostResumed()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onPause() {
        if (::webView.isInitialized && releasedUrl == null) webView.onPause()
        app.barebone.webview.WebViewHostRuntime.hostPaused()
        super.onPause()
    }

    override fun onDestroy() {
        if (::webView.isInitialized && releasedUrl == null) destroyWebView(webView)
        super.onDestroy()
    }

    private fun onPageMessage(message: WebMessageCompat, proxy: JavaScriptReplyProxy) {
        replyProxy = proxy
        val request = SettingsBridge.parseRequest(message.data) ?: return
        lifecycleScope.launch {
            val outcome = bridge.call(request.method, request.params)
            post(SettingsBridge.reply(request.id, outcome))
        }
    }

    private fun post(json: String) {
        runCatching { replyProxy?.postMessage(json) }
    }

    /** Tells the page what changed, so it re-fetches what it shows; bursts become one event per topic. */
    @OptIn(FlowPreview::class)
    private fun watch() {
        val app = BareboneApp.instance
        val topics: List<Flow<String>> = listOf(
            app.configStore.config.drop(1).map { "config" },
            app.repository.observeApps().drop(1).map { "apps" },
            app.repository.observeGrants().drop(1).map { "grants" },
            AgentKeyStore.changes.drop(1).map { "agent" },
            app.repository.observeLog().drop(1).map { "log" },
        )
        lifecycleScope.launch {
            var first = true
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Anything that changed while the screen was stopped: one event per topic when it comes back.
                if (!first) listOf("config", "apps", "grants", "agent", "log").forEach { post(SettingsBridge.event(it)) }
                first = false
                // Each topic is debounced on its own, so a busy log never delays a theme change.
                val jobs = topics.map { flow ->
                    launch { flow.debounce(EVENT_DEBOUNCE_MS).collect { post(SettingsBridge.event(it)) } }
                }
                jobs.forEach { it.join() }
            }
        }
        lifecycleScope.launch {
            app.configStore.config.drop(1).collect { cfg ->
                withContext(Dispatchers.Main) {
                    applyBareboneChrome(cfg)
                    if (releasedUrl == null) webView.applyBareboneTheme(cfg.colors)
                }
            }
        }
    }

    companion object {
        /** The message channel's JS name; the page sees `window.bbSettings`. */
        const val CHANNEL = "bbSettings"
        const val EXTRA_ROUTE = "route"
        private const val EVENT_DEBOUNCE_MS = 150L
        /** A page must have been off screen this long before low memory releases it (same as web apps). */
        private const val TRIM_AFTER_HIDDEN_MS = 30_000L
        private val ROUTE = Regex("[A-Za-z0-9/_.:%@+~-]{1,300}")

        /**
         * [route] is a hash path: `apps`, `apps/<id>` (the id percent-encoded), `agent`, ...; null opens the top.
         */
        fun intent(context: Context, route: String? = null): Intent =
            Intent(context, SettingsActivity::class.java).apply {
                if (route != null) putExtra(EXTRA_ROUTE, route)
            }

        /** The route in [intent] made safe to put in a URL fragment; null when there is none or it is not a plain path. */
        internal fun routeOf(intent: Intent?): String? =
            intent?.getStringExtra(EXTRA_ROUTE)?.trim()?.trimStart('/')?.takeIf { ROUTE.matches(it) && !it.contains("..") }

        internal fun urlFor(route: String?): String =
            "${SettingsPathHandler.ORIGIN}/index.html" + if (route != null) "#/$route" else ""
    }
}
