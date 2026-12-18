package app.barebone.webview

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import app.barebone.bridge.BareboneJsBridge
import app.barebone.device.DeviceTierProbe
import app.barebone.device.DeviceTierStore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Initialises Chromium in the background before the first web app opens. The first WebView built in a process
 * pays about 400 ms on the main thread for Chromium itself; a spare view here moves that cost to home's idle time.
 * The spare also loads about:blank once, which set up the browser side of the first navigation: measured on a phone,
 * a website's loadUrl to page started dropped from ~670 ms to ~415 ms. It is then destroyed. Keeping it alive bought
 * nothing more: each app has its own profile, so it starts its own renderer and never shares the spare's.
 * It is never handed to an app either: each web app sets its own profile before its first load, and the host's
 * WebView is an activity-bound subclass.
 */
object WebViewWarmup {
    /** Wait after home's first frame, so the warm-up does not compete with home's own start-up work. */
    private const val DELAY_MS = 1500L

    /**
     * The frame-time probe ([DeviceTierProbe]) runs once per install, [DeviceTierProbe.DELAY_MS] after launch, for
     * [DeviceTierProbe.WINDOW_MS]. A ~400 ms warm-up inside that window would skew it, so until the tier is stored the
     * warm-up waits for the window to pass; after that (every later start) it runs at [DELAY_MS].
     * DEVICE-UNCHECKED (perf): on a phone, check that the first web app open after a cold start no longer pays the
     * ~400 ms WebView construction (time from tapping an app to its first painted frame, against a build without warm-up).
     */
    private const val AFTER_PROBE_MS = DeviceTierProbe.DELAY_MS + DeviceTierProbe.WINDOW_MS + 500L

    private val scheduled = AtomicBoolean(false)


    /** Call once home has drawn its first frame. Runs at most once per process. */
    fun scheduleAfterFirstFrame(context: Context) {
        if (!scheduled.compareAndSet(false, true)) return
        val app = context.applicationContext
        val delay = if (DeviceTierStore.probed(app)) DELAY_MS else AFTER_PROBE_MS
        Handler(Looper.getMainLooper()).postDelayed({
            // Idle handler: runs only when the main thread has nothing else queued, so an open in progress is not held up.
            Looper.myQueue().addIdleHandler {
                run(app)
                false
            }
        }, delay)
    }

    private fun run(app: Context) {
        if (!BareboneJsBridge.webViewSupported() || BareboneWebViewConfig.isTooOld(app)) return
        runCatching {
            val spare = WebView(app)
            spare.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    // Destroy after the callback returns, never inside it.
                    view.post { view.destroy() }
                }
            }
            spare.loadUrl("about:blank")
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) ProfileStore.getInstance()
        }
    }
}
