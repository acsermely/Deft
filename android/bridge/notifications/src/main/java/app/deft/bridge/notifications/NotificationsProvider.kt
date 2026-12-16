package app.deft.bridge.notifications

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.NotificationsCatalog

/** The `notifications` bridge module group. */
class NotificationsProvider : BridgeModuleProvider {
    override val group = "notifications"

    override val catalog = NotificationsCatalog.catalog
}
