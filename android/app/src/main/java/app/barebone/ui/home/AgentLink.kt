package app.barebone.ui.home

import android.app.Activity
import android.content.Intent
import android.net.Uri
import app.barebone.bridge.UserGesture
import app.barebone.data.AppRepository
import app.barebone.ui.host.WebViewHostActivity
import app.barebone.ui.install.InstallActivity
import app.barebone.ui.setup.SetupSteps

/**
 * Where the home screen's agent bar goes: the web Agent when it is installed, else its page in the Store, else (no
 * Store either) the install sheet for the Agent. The Agent is an ordinary installed website; this is a shortcut to it.
 *
 * The action travels as the page's `#fragment`. Only the fragment may differ from the app's start address: the browser
 * then stays on the open page, so tapping the bar never reloads an Agent that is in the middle of an answer.
 *
 * DEVICE-UNCHECKED (agent-bar): on a phone, with the Agent installed, tap the bar (the box is focused, the keyboard
 * opens), the mic (dictation starts) and swipe up; do each again while the Agent is answering (the answer goes on).
 * Remove the Agent and tap the bar (the Store opens on the Agent's sheet); remove the Store too (the install sheet).
 */
object AgentLink {
    const val ORIGIN = "https://agent.app.acsermely.hu"
    const val INSTALL_LINK = "https://deft.fyi/i#src=https%3A%2F%2Fagent.app.acsermely.hu%2F"

    /** The Agent's id in the Store's catalog; `#agent` opens its details there. */
    const val STORE_ID = "agent"

    /** Focus the message box. */
    const val ASK = "ask"

    /** Start dictation. */
    const val LISTEN = "listen"

    /** [startUrl] with only its fragment changed; null (just open the app) without an action. */
    fun url(startUrl: String, action: String?): String? = action?.let { startUrl.substringBefore('#') + "#" + it }

    suspend fun open(activity: Activity, repo: AppRepository, action: String?) {
        val agent = repo.byOrigin(ORIGIN)
        val target = agent ?: repo.byOrigin(SetupSteps.STORE_ORIGIN)
        if (target == null) {
            activity.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(INSTALL_LINK)).setClass(activity, InstallActivity::class.java),
            )
            return
        }
        val what = if (agent != null) action else STORE_ID
        // The mic was tapped on the home bar, not in the page, and listening needs a tap.
        if (what == LISTEN) UserGesture.tappedInLauncher(target.id)
        activity.startActivity(WebViewHostActivity.intent(activity, target.id, url(target.startUrl, what), showKeyboard = what == ASK))
        repo.websiteRow(target.id)?.let { repo.recordWebLaunch(it) }
    }
}
