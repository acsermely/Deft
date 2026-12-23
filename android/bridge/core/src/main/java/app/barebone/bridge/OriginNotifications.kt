package app.barebone.bridge

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Base64
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationChannelGroupCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput

/**
 * Notifications posted for web apps. Each app gets its own channel group in system
 * settings; channel ids and notification tags carry the app id, so apps only see their own.
 */
object OriginNotifications {
    const val EXTRA_NOTIFY_EVENT = "barebone.notifyEvent"

    /** A plain notification on the app's default channel, for alarms and incoming calls. */
    fun post(context: Context, webAppId: String, appName: String, title: String, body: String, url: String? = null) {
        val nm = NotificationManagerCompat.from(context)
        val channelId = NotifySpec.androidChannelId(webAppId, NotifySpec.DEFAULT_CHANNEL)
        if (nm.getNotificationChannelCompat(channelId) == null) {
            createChannel(context, webAppId, appName, NotifySpec.Channel(NotifySpec.DEFAULT_CHANNEL, "Notifications", NotifySpec.Importance.DEFAULT, null))
        }
        val open = HostRuntime.ui.appIntent(context, webAppId, url).setIdentifier("$webAppId|$title")
        val pending = PendingIntent.getActivity(
            context,
            (webAppId + title).hashCode(),
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(app.barebone.bridge.core.R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify((webAppId + System.currentTimeMillis()).hashCode(), n) }
    }

    private fun ensureGroup(context: Context, webAppId: String, appName: String) {
        NotificationManagerCompat.from(context).createNotificationChannelGroup(
            NotificationChannelGroupCompat.Builder(NotifySpec.groupId(webAppId)).setName(appName).build(),
        )
    }

    fun createChannel(context: Context, webAppId: String, appName: String, channel: NotifySpec.Channel) {
        ensureGroup(context, webAppId, appName)
        val importance = when (channel.importance) {
            NotifySpec.Importance.MIN -> NotificationManagerCompat.IMPORTANCE_MIN
            NotifySpec.Importance.LOW -> NotificationManagerCompat.IMPORTANCE_LOW
            NotifySpec.Importance.DEFAULT -> NotificationManagerCompat.IMPORTANCE_DEFAULT
            NotifySpec.Importance.HIGH -> NotificationManagerCompat.IMPORTANCE_HIGH
        }
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(NotifySpec.androidChannelId(webAppId, channel.id), importance)
                .setName(channel.name)
                .setDescription(channel.description)
                .setGroup(NotifySpec.groupId(webAppId))
                .build(),
        )
    }

    fun channels(context: Context, webAppId: String): List<Pair<String, String>> {
        val prefix = NotifySpec.androidChannelId(webAppId, "")
        return NotificationManagerCompat.from(context).notificationChannelsCompat
            .filter { it.id.startsWith(prefix) }
            .map { it.id.removePrefix(prefix) to (it.name?.toString() ?: "") }
    }

    fun deleteChannel(context: Context, webAppId: String, id: String) {
        NotificationManagerCompat.from(context).deleteNotificationChannel(NotifySpec.androidChannelId(webAppId, id))
    }

    /** Uninstall: every notification and channel of the app goes. */
    fun removeAll(context: Context, webAppId: String) {
        val nm = NotificationManagerCompat.from(context)
        active(context, webAppId).forEach { nm.cancel(NotifySpec.tag(webAppId, it), 0) }
        runCatching { nm.deleteNotificationChannelGroup(NotifySpec.groupId(webAppId)) }
    }

    fun active(context: Context, webAppId: String): List<String> {
        val nm = context.getSystemService(android.app.NotificationManager::class.java) ?: return emptyList()
        return nm.activeNotifications.mapNotNull { NotifySpec.idFromTag(webAppId, it.tag) }.distinct()
    }

    fun cancel(context: Context, webAppId: String, id: String) {
        NotificationManagerCompat.from(context).cancel(NotifySpec.tag(webAppId, id), 0)
    }

    /**
     * Android tells two PendingIntents apart by request code and intent, never by extras. Two names can share a hash,
     * and an app picks its own notification ids, so the full name is on the intent as well ([Intent.setIdentifier]):
     * otherwise an app could take over the tap or the reply of another app's notification.
     */
    private fun name(webAppId: String, id: String, what: String) = "$webAppId|$id|$what"

    private fun requestCode(webAppId: String, id: String, what: String) = name(webAppId, id, what).hashCode()

    private fun actionIntent(context: Context, webAppId: String, id: String, action: String, mutable: Boolean): PendingIntent {
        val intent = Intent(context, NotifyActionReceiver::class.java).apply {
            this.action = NotifyActionReceiver.ACTION
            identifier = name(webAppId, id, action)
            putExtra(NotifyActionReceiver.EXTRA_APP, webAppId)
            putExtra(NotifyActionReceiver.EXTRA_ID, id)
            putExtra(NotifyActionReceiver.EXTRA_ACTION, action)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)
        return PendingIntent.getBroadcast(context, requestCode(webAppId, id, action), intent, flags)
    }

    /** Opens the app and, once its page subscribes, delivers `notifications.action {id, action}`. */
    private fun openIntent(context: Context, webAppId: String, id: String, action: String, url: String?): PendingIntent {
        val event = NotifyActionReceiver.payload(id, action, null)
        val open = HostRuntime.ui.appIntent(context, webAppId, url).putExtra(EXTRA_NOTIFY_EVENT, event)
            .setIdentifier(name(webAppId, id, "open:$action"))
        return PendingIntent.getActivity(
            context,
            requestCode(webAppId, id, "open:$action"),
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Posts [spec]; returns true when Android promoted it to a Live Update. */
    fun post(context: Context, webAppId: String, appName: String, spec: NotifySpec.Post): Boolean {
        val nm = NotificationManagerCompat.from(context)
        val channelId = NotifySpec.androidChannelId(webAppId, spec.channel)
        if (nm.getNotificationChannelCompat(channelId) == null) {
            if (spec.channel != NotifySpec.DEFAULT_CHANNEL) throw IllegalArgumentException("unknown channel ${spec.channel}; create it first")
            createChannel(context, webAppId, appName, NotifySpec.Channel(NotifySpec.DEFAULT_CHANNEL, "Notifications", NotifySpec.Importance.DEFAULT, null))
        }
        val b = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(app.barebone.bridge.core.R.drawable.ic_notification)
            .setContentTitle(spec.title)
            .setContentText(spec.body)
            .setSubText(appName)
            .setContentIntent(openIntent(context, webAppId, spec.id, "tap", spec.url))
            .setDeleteIntent(actionIntent(context, webAppId, spec.id, "dismiss", mutable = false))
            .setAutoCancel(!spec.ongoing)
            .setOngoing(spec.ongoing)
            .setOnlyAlertOnce(spec.silent)
            .setSilent(spec.silent)
        val bitmap = spec.imageBase64?.let { b64 ->
            runCatching { NotificationImage.decode(Base64.decode(b64, Base64.DEFAULT)) }.getOrNull()
        }
        val live = spec.live
        when {
            // BigPictureStyle keeps a notification from being promoted, so a Live Update shows the image as the large icon only.
            bitmap != null && live != null -> b.setLargeIcon(bitmap)
            bitmap != null -> b.setLargeIcon(bitmap).setStyle(NotificationCompat.BigPictureStyle().bigPicture(bitmap).bigLargeIcon(null as android.graphics.Bitmap?))
            spec.body.length > 60 -> b.setStyle(NotificationCompat.BigTextStyle().bigText(spec.body))
        }
        spec.progress?.let { b.setProgress(it.max, it.value, it.indeterminate) }
        spec.group?.let { b.setGroup("barebone:$webAppId:$it") }
        for (a in spec.actions) {
            val pi = if (a.open) openIntent(context, webAppId, spec.id, a.id, spec.url)
            else actionIntent(context, webAppId, spec.id, a.id, mutable = false)
            b.addAction(0, a.title, pi)
        }
        spec.reply?.let { r ->
            val input = RemoteInput.Builder(NotifyActionReceiver.KEY_REPLY).setLabel(r.label).build()
            b.addAction(
                NotificationCompat.Action.Builder(0, r.title, actionIntent(context, webAppId, spec.id, r.actionId, mutable = true))
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .build(),
            )
        }
        val plan = live?.let {
            val channelIsMin = (nm.getNotificationChannelCompat(channelId)?.importance ?: NotificationManagerCompat.IMPORTANCE_DEFAULT) <= NotificationManagerCompat.IMPORTANCE_MIN
            NotifySpec.livePlan(it, Build.VERSION.SDK_INT, LiveUpdates.canPostPromoted(context), channelIsMin)
        }
        if (live != null) {
            val time = live.countdownTo ?: live.chronometerFrom
            if (time != null) {
                b.setWhen(time).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(live.countdownTo != null)
            }
            // Android keeps a countdown chronometer ticking into negative numbers; remove the notification at the end
            // time so a timer never shows "-0:12" when the app forgot (or was not running) to cancel it.
            live.countdownTo?.let { end -> b.setTimeoutAfter((end - System.currentTimeMillis()).coerceAtLeast(1L)) }
            // The plain bar is the fallback before Android 16 (segments collapse into one); ProgressStyle replaces it on 36+.
            if (live.progress != null) b.setProgress(live.progress.max, live.progress.value, false)
        }
        var notification = b.build()
        var promoted = false
        if (live != null && plan != null && (plan.promote || plan.progressStyle)) {
            LiveUpdates.apply(context, notification, live, plan)?.let { notification = it; promoted = plan.promote }
        }
        nm.notify(NotifySpec.tag(webAppId, spec.id), 0, notification)
        return promoted
    }
}
