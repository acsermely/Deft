package app.barebone.bridge.notifications

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.NotificationsCatalog
import app.barebone.bridge.modules.NotifyModule

/** The `notifications` bridge module group. */
class NotificationsProvider : BridgeModuleProvider {
    override val group = "notifications"

    override val catalog = NotificationsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "notifications" to NotifyModule(host),
    )

    override val argSchemas = mapOf(
        "notifications.post" to ArgSchema(
            stringMax = mapOf("title" to 256, "body" to 4_096, "url" to 8_192, "id" to 64, "channel" to 32, "group" to 64, "image" to 1_400_000),
            arrayMax = mapOf("actions" to 3),
        ),
        "notifications.update" to ArgSchema(
            stringMax = mapOf("title" to 256, "body" to 4_096, "url" to 8_192, "id" to 64, "channel" to 32, "group" to 64, "image" to 1_400_000),
            arrayMax = mapOf("actions" to 3),
        ),
        "notifications.cancel" to ArgSchema(stringMax = mapOf("id" to 64)),
        "notifications.list" to ArgSchema(),
        "notifications.createChannel" to ArgSchema(stringMax = mapOf("id" to 32, "name" to 40, "importance" to 16, "description" to 200)),
        "notifications.deleteChannel" to ArgSchema(stringMax = mapOf("id" to 32)),
        "notifications.listChannels" to ArgSchema(),
    )
}
