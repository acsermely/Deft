package app.deft.bridge.notification_listener

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.NotificationListenerCatalog

/** The `notification-listener` bridge module group. */
class NotificationListenerProvider : BridgeModuleProvider {
    override val group = "notification-listener"

    override val catalog = NotificationListenerCatalog.catalog
}
