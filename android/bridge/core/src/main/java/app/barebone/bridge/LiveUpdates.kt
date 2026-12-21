package app.barebone.bridge

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.util.Log

/**
 * Android 16 (API 36) Live Updates: a promoted ongoing notification with a status-bar chip.
 * Only the standard platform API is used (no vendor SDKs), so the same call works on every
 * Android 16 phone; One UI also shows promoted notifications in its Now Bar.
 *
 * The build compiles against SDK 35, which does not have these methods, so they are called by
 * reflection on the public API 36 classes: `Notification.Builder.setRequestPromotedOngoing`,
 * `setShortCriticalText`, `Notification.ProgressStyle` and
 * `NotificationManager.canPostPromotedNotifications`. They are public SDK methods, not hidden APIs.
 * Once compileSdk is 36 these can become direct calls.
 *
 * DEVICE-UNCHECKED (notifications): on an Android 16 phone (e.g. Galaxy A16, One UI 8.5) post
 * `{title, body, live: {chip: "5m", countdown: Date.now() + 300000}}` and check that the chip
 * appears in the status bar, that the countdown ticks down in the chip and the shade, that
 * `live.progress` with `segments` draws a segmented ProgressStyle bar, that the notification shows
 * in the Samsung Now Bar on the lock screen, and that `promoted` is false (and a plain ongoing
 * notification still posts) after turning off "Live notifications" for the launcher in system settings.
 */
object LiveUpdates {
    private const val TAG = "LiveUpdates"

    fun canPostPromoted(context: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT < NotifySpec.API_LIVE_UPDATES) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching { nm.javaClass.getMethod("canPostPromotedNotifications").invoke(nm) as Boolean }
            .onFailure { Log.w(TAG, "canPostPromotedNotifications", it) }
            .getOrDefault(false)
    }

    /** Returns [notification] rebuilt with the API 36 parts of [plan], or null if the platform refused them. */
    fun apply(context: Context, notification: Notification, live: NotifySpec.Live, plan: NotifySpec.LivePlan): Notification? =
        runCatching {
            val b = Notification.Builder.recoverBuilder(context, notification)
            val bc = Notification.Builder::class.java
            if (plan.promote) {
                bc.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType).invoke(b, true)
                live.chip?.let { bc.getMethod("setShortCriticalText", String::class.java).invoke(b, it) }
            }
            val p = live.progress
            if (plan.progressStyle && p != null) {
                val styleClass = Class.forName("android.app.Notification\$ProgressStyle")
                val segmentClass = Class.forName("android.app.Notification\$ProgressStyle\$Segment")
                val segmentOf = segmentClass.getConstructor(Int::class.javaPrimitiveType)
                val style = styleClass.getConstructor().newInstance()
                val segments = NotifySpec.segmentLengths(p.max, p.segments).map { segmentOf.newInstance(it) }
                styleClass.getMethod("setProgressSegments", List::class.java).invoke(style, segments)
                styleClass.getMethod("setProgress", Int::class.javaPrimitiveType).invoke(style, p.value)
                b.setStyle(style as Notification.Style)
            }
            b.build()
        }.onFailure { Log.w(TAG, "Live Update not applied; posting a plain ongoing notification", it) }.getOrNull()
}
