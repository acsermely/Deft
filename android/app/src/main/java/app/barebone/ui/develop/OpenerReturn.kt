package app.barebone.ui.develop

import android.app.Activity
import app.barebone.ui.host.WebViewHostActivity
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * The way back to the web app that called `develop.open`, for the screens between that call and the opened app. They
 * sit on the home screen's task, so one that just closes would leave the user at home. Does nothing for an app opened
 * from anywhere else ([WebViewHostActivity.EXTRA_RETURN_TO] is not set). Main thread.
 */
class OpenerReturn(private val activity: Activity) {
    private var settled = false
    private val opener: String? get() = activity.intent.getStringExtra(WebViewHostActivity.EXTRA_RETURN_TO)

    /** The next screen takes over: this one closes without an answer. */
    fun handOver() {
        settled = true
    }

    /** The app opens. Back from it is the app's own business from here on. */
    fun opened() = settle(true)

    /** Call before the screen closes: unless the app opened, its opener comes back. */
    fun closing() {
        val back = opener
        if (settled || back == null) return
        settle(false)
        activity.startActivity(WebViewHostActivity.intent(activity, back))
    }

    /** Call from onDestroy: Home was pressed, so the opener only gets its answer. */
    fun destroyed() {
        if (activity.isFinishing) settle(false)
    }

    private fun settle(opened: Boolean) {
        if (settled) return
        settled = true
        opener?.let { waiting.remove(it)?.complete(opened) }
    }

    companion object {
        private val waiting = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

        /** Resolves once the app that [opener] is about to open did, or did not. A newer call ends an older one. */
        fun expect(opener: String): CompletableDeferred<Boolean> =
            CompletableDeferred<Boolean>().also { waiting.put(opener, it)?.complete(false) }

        fun forget(opener: String, done: CompletableDeferred<Boolean>) {
            waiting.remove(opener, done)
        }
    }
}
