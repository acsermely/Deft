package app.barebone.ui.setup

import android.app.Activity
import android.app.Application
import android.os.Bundle
import app.barebone.ui.home.HomeActivity

/**
 * Tells the home screen when the user has just opened Barebone: no launcher activity was started,
 * and now the home screen is. Moving between the launcher's own screens (a web app, the
 * dashboard, a consent sheet) never drops the count to zero, so those don't count as an open.
 *
 * An open that starts on another screen (coming back from Settings to the setup screen, or to a
 * web app from Recents) is not flagged, so setup doesn't reappear behind a screen the user chose.
 * A configuration change (dark mode, font size) stops and restarts the home screen; that is not
 * an open either.
 */
object OpenTracker : Application.ActivityLifecycleCallbacks {
    private var startedCount = 0
    private var recreating = false
    private var homeOpened = false

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(this)
    }

    /** True once per open; the home screen calls it from onStart. Main thread. */
    fun consumeHomeOpen(): Boolean {
        val opened = homeOpened
        homeOpened = false
        return opened
    }

    override fun onActivityStarted(activity: Activity) {
        if (startedCount == 0 && !recreating && activity is HomeActivity) homeOpened = true
        recreating = false
        startedCount++
    }

    override fun onActivityStopped(activity: Activity) {
        startedCount = (startedCount - 1).coerceAtLeast(0)
        if (activity.isChangingConfigurations) recreating = true
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
