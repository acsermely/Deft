package app.barebone.agent

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import app.barebone.R
import app.barebone.ui.agentapp.AgentActivity
import app.barebone.ui.home.HomeActivity

object AgentNotify {
    const val CHANNEL = "agent"

    /**
     * Its own group: ungrouped, Android auto-bundled the agent's notification with other Barebone foreground notifications
     * (an app's foreground.start notice), and the bundle's status-bar icon replaced the agent's own, so news from the agent looked like
     * any other Barebone notification. A group key alone is not enough: Android 15 (and One UI) also bundle a group that
     * has no summary, so the agent posts its own summary ([SUMMARY_ID]) with the send-button icon.
     */
    private const val GROUP = "app.barebone.agent"
    private const val SUMMARY_ID = 0xA6E46

    /**
     * Barebone ember, the send button's colour in ic_agent_notify_color: tints the small icon where the system allows a
     * colour (notification shade, heads-up). The status bar always draws it in one colour.
     */
    private const val ACCENT = 0xFFE8622C.toInt()
    private const val DONE_ID = 0xA6E47

    fun idForTab(tabId: String?): Int {
        if (tabId.isNullOrBlank()) return DONE_ID
        return DONE_ID xor tabId.hashCode()
    }

    fun screenLocked(context: Context): Boolean {
        val app = context.applicationContext
        val locked = app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val interactive = app.getSystemService(PowerManager::class.java)?.isInteractive != false
        return locked || !interactive
    }

    fun post(
        context: Context,
        title: String,
        body: String,
        openAgent: Boolean = false,
        id: Int? = null,
        tabId: String? = null,
    ) {
        val app = context.applicationContext
        val nm = NotificationManagerCompat.from(app)
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(app.getString(R.string.agent_channel))
                .build(),
        )
        // The Barebone agent app opens on the session (or tab) the notification is about; without openAgent it is Home.
        val open = if (openAgent) {
            AgentActivity.intent(app, sessionId = tabId?.takeIf { it.isNotBlank() })
        } else {
            Intent(app, HomeActivity::class.java)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            app,
            (title + (tabId ?: "")).hashCode(),
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val avatar = IconCompat.createWithResource(app, R.drawable.ic_agent_notify_color)
        val agent = Person.Builder()
            .setName(app.getString(R.string.agent_notify_title))
            .setIcon(avatar)
            .setBot(true)
            .build()
        val n = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_agent_notify)
            .setColor(ACCENT)
            .setGroup(GROUP)
            .setLargeIcon(avatar.toIcon(app))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(
                NotificationCompat.MessagingStyle(agent)
                    .addMessage(body, System.currentTimeMillis(), agent),
            )
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        // DEVICE-UNCHECKED (agent notify): with an app's foreground notification showing (foreground.start), an agent
        // notification should put the lone send-button disc in the status bar on its own and stay there, not fold
        // into the Barebone bundle.
        runCatching {
            nm.notify(id ?: idForTab(tabId), n)
            nm.notify(SUMMARY_ID, summary(app, pending))
        }
    }

    /** The group's summary: what the status bar and the collapsed shade show for the agent's notifications. */
    private fun summary(app: Context, open: PendingIntent) =
        NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_agent_notify)
            .setColor(ACCENT)
            .setContentTitle(app.getString(R.string.agent_notify_title))
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

    fun postDone(context: Context, title: String, body: String, tabId: String = "") {
        val key = tabId.takeIf { it.isNotBlank() }
        post(context, title, body, openAgent = true, id = idForTab(key), tabId = key)
    }

    fun cancelTab(context: Context, tabId: String?) {
        val app = context.applicationContext
        val nm = NotificationManagerCompat.from(app)
        nm.cancel(idForTab(tabId))
        // The summary goes with the last agent notification, or it would linger as an empty group.
        val left = runCatching {
            nm.activeNotifications.count { it.notification.group == GROUP && it.id != SUMMARY_ID }
        }.getOrDefault(0)
        if (left == 0) nm.cancel(SUMMARY_ID)
    }
}
