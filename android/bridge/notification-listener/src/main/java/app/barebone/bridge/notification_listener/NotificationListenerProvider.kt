package app.barebone.bridge.notification_listener

import android.app.NotificationManager
import android.content.Context
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.NotificationsSpec
import app.barebone.bridge.gen.NotificationListenerCatalog
import app.barebone.bridge.modules.NotificationsModule
import app.barebone.catalog.Capability
import app.barebone.notifications.BareboneNotificationListener
import app.barebone.special.SystemAccess

/** The `notification-listener` bridge module group. */
class NotificationListenerProvider : BridgeModuleProvider {
    override val group = "notification-listener"

    override val catalog = NotificationListenerCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "android.notifications" to NotificationsModule(host),
    )

    override val argSchemas = mapOf(
        // Android notification keys are "<user>|<package>|<id>|<tag>|<uid>"; replies at most 1000 characters.
        "android.notifications.active" to ArgSchema(),
        "android.notifications.dismiss" to ArgSchema(stringMax = mapOf("key" to NotificationsSpec.KEY_MAX)),
        "android.notifications.reply" to ArgSchema(
            stringMax = mapOf("key" to NotificationsSpec.KEY_MAX, "actionIndex" to 4, "text" to NotificationsSpec.REPLY_MAX),
        ),
        "android.notifications.open" to ArgSchema(stringMax = mapOf("key" to NotificationsSpec.KEY_MAX)),
    )

    // --- hand-written ---
    /**
     * Sends another app's tap action, which usually opens a screen, so a background run gets `needs_foreground`.
     * (No android.a11y.* method is listed anywhere: they act on whatever app is in front, never the holder's hidden page.)
     */
    override val uiMethods = setOf("android.notifications.open")

    // The launcher's own listener component, not just any listener of this package.
    override fun systemAccessGranted(context: Context, access: SystemAccess): Boolean? =
        if (access != SystemAccess.NOTIFICATION_LISTENER) null
        else context.getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(BareboneNotificationListener.component(context)) == true

    override fun systemAccessComponent(context: Context, access: SystemAccess): String? =
        if (access == SystemAccess.NOTIFICATION_LISTENER) BareboneNotificationListener.component(context).flattenToString() else null

    /** A connected listener starts forwarding and shows "in use" now. */
    override fun onSpecialGranted(context: Context, cap: Capability) {
        if (cap == Capability.NOTIFICATIONS_LISTEN) BareboneNotificationListener.syncUse(context)
    }
}
