package app.deft.webview

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.deft.R
import app.deft.agent.AgentNotify

/**
 * Debug builds only: posts the agent's "finished" notification without running the agent, to see its status-bar
 * icon and shade card on a real phone.
 * adb shell am broadcast -n app.barebone.debug/app.deft.webview.DebugAgentNotifyReceiver --es body "Done. Renamed the app."
 */
class DebugAgentNotifyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra("title") ?: context.getString(R.string.agent_notify_title)
        val body = intent.getStringExtra("body") ?: context.getString(R.string.agent_notify_done)
        AgentNotify.postDone(context, title, body, "debug-preview")
    }
}
