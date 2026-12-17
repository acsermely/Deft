package app.barebone.ui.setup

import android.content.Context
import android.os.SystemClock

// DEVICE-UNCHECKED (setup-return): unit-tested only. Check: with another launcher as home, open setup and accept the
// home-app prompt: setup comes back (not the home screen) on the browser step; accept the browser prompt: it moves to
// the link step; Done closes it to home. Pressing Home while setup is open without a prompt leaves setup in Recents.
/**
 * Keeps [SetupReturn] across the role prompt. Stored in preferences, not only in memory: becoming the home app may
 * restart Barebone's process before the home screen starts. elapsedRealtime survives that (a reboot resets it, and
 * then the stored window is in the future at most [SetupReturn.PROMPT_OPEN_MS], which [take] bounds).
 * Main thread.
 */
object SetupFlow {
    private const val PREFS = "setup_flow"
    private const val KEY_UNTIL = "return_until"

    private fun read(context: Context) =
        SetupReturn(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_UNTIL, 0L))

    private fun write(context: Context, r: SetupReturn) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_UNTIL, r.until).apply()
    }

    fun arm(context: Context) = write(context, read(context).armed(SystemClock.elapsedRealtime()))
    fun resultArrived(context: Context) = write(context, read(context).resultArrived(SystemClock.elapsedRealtime()))
    fun disarm(context: Context) = write(context, SetupReturn())

    /**
     * The home screen calls this when it starts: true (once) when a role prompt from setup just returned or is still
     * open, so home should bring setup back to the front.
     */
    fun take(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        val r = read(context)
        val back = r.shouldReturn(now) && r.until - now <= SetupReturn.PROMPT_OPEN_MS
        if (r.until != 0L) disarm(context)
        return back
    }
}
