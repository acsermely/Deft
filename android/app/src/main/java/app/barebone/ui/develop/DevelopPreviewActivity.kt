package app.barebone.ui.develop

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.IBinder
import android.util.Log
import android.webkit.ConsoleMessage
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.barebone.BareboneApp
import app.barebone.bridge.BareboneJsBridge
import app.barebone.bridge.BridgeService
import app.barebone.bridge.GrantedPrefixes
import app.barebone.registry.BareboneManifestParser
import app.barebone.data.InstalledWebApp
import app.barebone.ui.theme.applyBareboneTheme
import android.webkit.PermissionRequest
import app.barebone.webview.WebMediaGrants
import app.barebone.webview.WebViewFinding
import app.barebone.data.originMatches
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import app.barebone.ui.host.WebViewHostActivity
import app.barebone.webview.BareboneNavigation
import app.barebone.webview.BareboneWebViewConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import app.barebone.webview.CspPolicy
import app.barebone.webview.LocalOriginPathHandler
import app.barebone.webview.LocalPagePolicies
import app.barebone.webview.MyAppDebugLog
import app.barebone.webview.WebViewFindings
import java.io.File

/**
 * Shows the staged version of an app a web page is building (`develop.preview`): its files from a private copy, served
 * under the origin of the installed app (the bridge only talks to that origin), in a throwaway WebView profile so the
 * staged code never touches the live app's storage. Like the on-device agent's preview, the page gets `window.barebone`
 * with the installed app's identity and its existing grants: nothing new is granted, and a capability only the staged
 * manifest declares is not granted (the bridge checks the installed app's declared list). An app that is not installed
 * yet is shown on its own `<slug>.preview.barebone.internal` origin without a bridge. Back closes it and returns to the
 * app that asked.
 *
 * DEVICE-UNCHECKED (develop): on a phone, stage a change to an app and call develop.preview; check the changed page
 * shows, links to other sites do not load inside it, and Back returns to the calling app.
 */
class DevelopPreviewActivity : ComponentActivity() {
    private var id = ""
    private var webAppId: String? = null
    private var view: WebView? = null
    private var bridge: BareboneJsBridge? = null
    private var connection: ServiceConnection? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        current?.takeIf { it !== this }?.finish()
        current = this
        id = intent.getStringExtra(EXTRA_ID).orEmpty()
        webAppId = intent.getStringExtra(EXTRA_WEB_APP_ID)
        val slug = intent.getStringExtra(EXTRA_SLUG).orEmpty()
        val dir = File(intent.getStringExtra(EXTRA_DIR).orEmpty())
        if (!dir.isDirectory || slug.isEmpty()) {
            DevelopRequests.previewLoaded(id, false)
            finish()
            return
        }
        setTitle("Preview: $slug")
        // The installed app, when there is one, gives the preview its origin, identity and grants.
        val installed: InstalledWebApp? = runBlocking(Dispatchers.IO) {
            // A workspace app whose launcher row was never written (made before rows carried the slug) has no
            // bySlug match: write its row the way Apply does, so the preview still gets its origin and bridge.
            runCatching { BareboneApp.instance.repository.bySlug(slug) }.getOrNull()
                ?: runCatching { BareboneApp.instance.repository.ensureWorkspaceApp(slug) }
                    .onFailure { android.util.Log.w("DevelopPreview", "$slug has no launcher row: ${it.message}") }
                    .getOrNull()
        }?.takeIf { it.workspaceSlug == slug }
        val origin = installed?.origin ?: "https://$slug.preview.barebone.internal"
        val host = LocalOriginPathHandler.hostOfOrigin(origin)
        val policy = installed?.let {
            runBlocking(Dispatchers.IO) { runCatching { BareboneApp.instance.repository.cspPolicyFor(it) }.getOrNull() }
        } ?: CspPolicy()
        val loader = LocalOriginPathHandler.loader(dir, host, policy, installed?.id)
        // The real host starts each open with an empty ring; a preview does the same, then fills it as the host does.
        MyAppDebugLog.clear(slug)
        val web = WebView(this)
        view = web
        BareboneWebViewConfig.apply(web, geolocation = false, profileName = PROFILE)
        val jsClient = if (installed != null) runCatching { BareboneJsBridge.clientJs(this) }.getOrNull() else null
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            // The bridge client (when there is a bridge) and the Trusted Types policies every local page gets, so the
            // runtime's html/render work.
            WebViewCompat.addDocumentStartJavaScript(web, (jsClient?.plus("\n") ?: "") + LocalPagePolicies.js + "\n" + WebViewFindings.HOOK_JS, setOf(origin))
        }
        if (installed != null && jsClient != null && BareboneJsBridge.webViewSupported()) attachBridge(web, installed)
        web.webChromeClient = object : WebChromeClient() {
            // Camera and microphone: the same answer the real host gives the installed app (its launcher grant plus
            // Android's permission). A not-yet-installed app has no grants to borrow, so it is refused and the page
            // sees the usual NotAllowedError. Without this override WebView denies every request silently.
            override fun onPermissionRequest(request: PermissionRequest?) {
                request ?: return
                val app = installed
                if (app == null || !originMatches(request.origin.toString(), app.origin)) {
                    MyAppDebugLog.append(slug, WebViewFinding("WARN", "permission", "Camera/microphone refused in Preview: ${if (app == null) "the app is not installed yet (Apply once)" else "not the app's own frame"}"))
                    request.deny()
                    return
                }
                lifecycleScope.launch {
                    var granted: Array<String> = emptyArray()
                    try {
                        granted = WebMediaGrants.grants(this@DevelopPreviewActivity, request, app)
                    } catch (e: Exception) {
                        Log.w(TAG, "media request failed", e)
                    } finally {
                        runCatching { if (granted.isEmpty() || isDestroyed) request.deny() else request.grant(granted) }
                    }
                }
            }

            // Console errors of the staged page: the only way to see why a preview misbehaves on a release build.
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR || m.messageLevel() == ConsoleMessage.MessageLevel.WARNING) {
                    Log.w(TAG, "$slug ${m.sourceId()}:${m.lineNumber()}: ${m.message()}")
                }
                // The same ring the real host fills, so develop.debug shows what the previewed page logged.
                WebViewFindings.fromConsole(m)?.let { MyAppDebugLog.append(slug, it) }
                return true
            }

            override fun onJsAlert(v: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                result?.cancel()
                return true
            }

            override fun onJsConfirm(v: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                result?.cancel()
                return true
            }

            override fun onJsPrompt(v: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?): Boolean {
                result?.cancel()
                return true
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val response = loader.shouldInterceptRequest(request.url)
                WebViewFindings.fromIntercept(request.isForMainFrame, request.url.toString(), response?.statusCode)
                    ?.let { MyAppDebugLog.append(slug, it) }
                return response
            }

            // Nothing leaves the preview: links to other sites do not open from here. Https frames (a map) follow the CSP.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (BareboneNavigation.allowSubframe(url, request.isForMainFrame)) return false
                return !url.startsWith(origin)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (installed != null) view.applyBareboneTheme(BareboneApp.instance.configStore.config.value.colors)
                DevelopRequests.previewLoaded(id, true)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (WebViewFindings.shouldRecordLoad(request.isForMainFrame, error.description)) {
                    MyAppDebugLog.append(slug, WebViewFindings.load(error.description, request.url.toString()))
                }
                if (request.isForMainFrame) DevelopRequests.previewLoaded(id, false)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (WebViewFindings.shouldRecordHttp(request.isForMainFrame, request.url.toString())) {
                    MyAppDebugLog.append(slug, WebViewFindings.http(errorResponse.statusCode, request.url.toString()))
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = Unit
        }
        web.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setContentView(web)
        val start = runCatching {
            BareboneManifestParser.parse(File(dir, "manifest.json").readText()).startUrl
        }.getOrDefault("./index.html").removePrefix("./").trimStart('/')
        web.loadUrl("$origin/$start")
    }

    /**
     * The bridge as the on-device agent's preview had it: the installed app's identity, its stored grants, the
     * bridge service for events and confirmations.
     *
     * DEVICE-UNCHECKED (develop): preview an app that uses a granted capability (storage, notify) and check
     * `window.barebone` answers; a capability not granted is refused or asked for as in the app itself.
     */
    private fun attachBridge(web: WebView, installed: InstalledWebApp) {
        val b = BareboneJsBridge(installed, emptySet(), lifecycleScope)
        bridge = b
        runCatching { b.attach(web) }.onFailure { Log.w(TAG, "bridge attach failed", it) }
        lifecycleScope.launch {
            val gates = GrantedPrefixes.gatesForApp(BareboneApp.instance.repository, installed)
            b.applyGates(gates)
            b.sendGrants()
        }
        BridgeService.start(this)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val svc = (binder as BridgeService.LocalBinder).service()
                b.service = svc
                svc.registerSink(b)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                b.service = null
            }
        }
        connection = conn
        bindService(Intent(this, BridgeService::class.java), conn, Context.BIND_AUTO_CREATE)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finish()
    }

    // WebView.pauseTimers is process-wide: the Agent's page pausing as Preview opens over it froze this page too,
    // which showed as a black, dead preview. Counting as a host keeps timers running while Preview is in front.
    override fun onResume() {
        super.onResume()
        app.barebone.webview.WebViewHostRuntime.hostResumed()
    }

    override fun onPause() {
        app.barebone.webview.WebViewHostRuntime.hostPaused()
        super.onPause()
    }

    override fun onDestroy() {
        if (current === this) current = null
        bridge?.let { b -> b.service?.unregisterSink(b); b.service = null }
        connection?.let { runCatching { unbindService(it) } }
        bridge = null
        connection = null
        view?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        view = null
        DevelopRequests.forgetPreview(id)
        // The staged page's storage goes with it.
        BareboneWebViewConfig.deleteProfile(PROFILE)
        super.onDestroy()
    }

    override fun finish() {
        super.finish()
        webAppId?.let { startActivity(WebViewHostActivity.intent(this, it).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
    }

    companion object {
        const val EXTRA_ID = "requestId"
        const val EXTRA_WEB_APP_ID = "webAppId"
        const val EXTRA_SLUG = "slug"
        const val EXTRA_DIR = "dir"
        private const val TAG = "DevelopPreview"
        private const val PROFILE = "develop-preview"

        @Volatile
        private var current: DevelopPreviewActivity? = null

        fun intent(context: Context, id: String, webAppId: String, slug: String, dir: String): Intent =
            Intent(context, DevelopPreviewActivity::class.java)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_WEB_APP_ID, webAppId).putExtra(EXTRA_SLUG, slug).putExtra(EXTRA_DIR, dir)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
