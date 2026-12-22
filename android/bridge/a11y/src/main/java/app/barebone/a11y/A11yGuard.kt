package app.barebone.a11y

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Window
import app.barebone.bridge.A11ySpec
import java.util.Collections
import java.util.WeakHashMap

// DEVICE-UNCHECKED (accessibility service): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: an automation sample taps a button in another app; grant screens stay unreadable,
// and so does the Agent while other web apps stay readable.
// Remove this note once checked.
/**
 * Knows when a guarded launcher screen ([A11ySpec.guardedLauncherActivity]: consent,
 * confirm, special grant, handler picker, keystore unlock, dashboard, pickers), or a web app window
 * that must not be driven ([GuardedWindow]: an app that builds apps, like the Agent), is started, so
 * the accessibility service can leave every launcher window out and refuse to act while it shows.
 * The service runs in the launcher's process, so this is read directly.
 *
 * A gesture dispatched before such a screen opened could still land on it (gestures last up to
 * 10 s). Guarded screens therefore drop touches while a holder's gesture is in flight
 * ([gestureStarted] / [gestureEnded]); the user taps again once it ends.
 */
object A11yGuard : Application.ActivityLifecycleCallbacks {
    private val started: MutableSet<Activity> = Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

    @Volatile private var gestureUntil = 0L

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(this)
    }

    /** True while a guarded launcher screen is started (visible or about to be). */
    fun guardedVisible(): Boolean = synchronized(started) { started.any(::guarded) }

    /** A holder's gesture of [durationMs] begins now. */
    fun gestureStarted(durationMs: Long) {
        gestureUntil = SystemClock.uptimeMillis() + durationMs + GRACE_MS
    }

    fun gestureEnded() {
        gestureUntil = SystemClock.uptimeMillis() + GRACE_MS
    }

    private fun gestureInFlight(): Boolean = SystemClock.uptimeMillis() < gestureUntil

    private fun guarded(activity: Activity) =
        A11ySpec.guardedWindow(activity.javaClass.name, (activity as? GuardedWindow)?.a11yGuarded == true)


    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) {
        // A window whose answer may change gets the touch guard too; it asks at each touch.
        if (!guarded(activity) && activity !is GuardedWindow) return
        val window = activity.window ?: return
        val current = window.callback ?: return
        if (current !is TouchGuard) window.callback = TouchGuard(current) { guarded(activity) }
    }

    override fun onActivityStarted(activity: Activity) {
        started += activity
    }

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) {
        started -= activity
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) {
        started -= activity
    }

    private class TouchGuard(private val inner: Window.Callback, private val on: () -> Boolean) : Window.Callback by inner {
        override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
            if (gestureInFlight() && on()) return true
            return inner.dispatchTouchEvent(event)
        }
    }

    private const val GRACE_MS = 150L
}
