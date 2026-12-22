package app.barebone.ui.setup

import android.content.Context
import android.util.Log
import app.barebone.BareboneApp
import app.barebone.registry.WebsiteApps
import app.barebone.ui.home.AgentLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The websites Barebone comes with: the Store and the Agent. Setup installs them in the background with no install
 * sheet, because installing a website grants nothing: each of its capabilities is still asked, on setup's last step or
 * at its first use. They go into the recents dock too, so a new home screen is not empty.
 *
 * Each is added once. One the user removes stays removed, and a phone that was set up before this existed gets nothing
 * until setup is opened there. What could not be fetched (offline) is tried again when the home screen starts.
 *
 * DEVICE-UNCHECKED (starter-apps): on a phone without Barebone, install it and open it: both apps appear in all apps and
 * in the dock (Agent first) while setup is open. Repeat in airplane mode, finish setup, go online and press Home: they
 * appear. Remove the Store, press Home and reopen setup: it does not come back.
 */
object StarterApps {
    /** Install order: the last one is the newest in the dock, which shows it first. */
    val ORIGINS = listOf(SetupSteps.STORE_ORIGIN, AgentLink.ORIGIN)

    enum class Status { IDLE, WORKING, FAILED }

    private val _status = MutableStateFlow(Status.IDLE)
    val status: StateFlow<Status> = _status

    private const val PREFS = "starter_apps"
    private const val KEY_WANTED = "wanted"
    private const val KEY_DONE = "done"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** What is still to be added: nothing until setup asked for it. Pure. */
    fun pending(wanted: Boolean, done: Set<String>): List<String> = if (wanted) ORIGINS.filter { it !in done } else emptyList()

    fun pending(context: Context): List<String> =
        prefs(context).let { pending(it.getBoolean(KEY_WANTED, false), it.getStringSet(KEY_DONE, null).orEmpty()) }

    /** Setup opened: add them now, and from here on whenever the home screen starts until both are in. Main thread. */
    fun want(context: Context) {
        prefs(context).edit().putBoolean(KEY_WANTED, true).apply()
        resume(context)
    }

    /** Goes on with what is still missing; does nothing when there is nothing, or while it is already at it. Main thread. */
    fun resume(context: Context) {
        val app = context.applicationContext
        if (_status.value == Status.WORKING || pending(app).isEmpty()) return
        _status.value = Status.WORKING
        BareboneApp.instance.ioScope.launch {
            var failed = false
            try {
                for (origin in pending(app)) {
                    try {
                        add(app, origin)
                        val done = prefs(app).getStringSet(KEY_DONE, null).orEmpty() + origin
                        prefs(app).edit().putStringSet(KEY_DONE, done).commit()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed = true
                        Log.w("StarterApps", "$origin not added: ${e.message}")
                    }
                }
            } finally {
                _status.value = if (failed) Status.FAILED else Status.IDLE
            }
        }
    }

    private suspend fun add(context: Context, origin: String) {
        val repo = BareboneApp.instance.repository
        if (repo.byOrigin(origin) != null) return
        val offer = WebsiteApps.inspect("$origin/")
        // Without the sheet nobody sees where a redirect led, so only the expected site is stored.
        require(offer.app.origin == origin) { "moved to ${offer.app.origin}" }
        // A captive portal or an error page has no manifest, and would be stored as a plain page.
        require(offer.app.barebone != null) { "no Barebone manifest" }
        val id = WebsiteApps.install(context, repo, offer)
        repo.websiteRow(id)?.let { repo.recordWebLaunch(it) }
    }
}
