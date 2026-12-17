package app.barebone.assist

import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import app.barebone.roles.RoleSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// DEVICE-UNCHECKED (extra roles (browser, assistant, wallpaper)): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: each role can be granted to one origin and reverted in system settings.
// Remove this note once checked.
/**
 * Android starts a session when the user asks for the assistant. The session shows
 * nothing: it opens the app holding `android.role.assistant` with `android.role.assistant.invoked {source: "assist-gesture"}` and hides. The
 * assist data Android may offer (the screen in front) is never read or passed on.
 */
class BareboneAssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = BareboneAssistSession(this)
}

private class BareboneAssistSession(context: Context) : VoiceInteractionSession(context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        scope.launch {
            // Started while the session is showing: Android lets the bound assistant open an activity.
            runCatching { AssistLaunch.open(context, RoleSpec.ASSIST_SOURCE_GESTURE) }
            hide()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
