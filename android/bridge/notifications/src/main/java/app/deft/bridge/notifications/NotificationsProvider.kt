package app.deft.bridge.notifications

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.NotificationsCatalog
import app.deft.bridge.modules.NotifyModule

/** The `notifications` bridge module group. */
class NotificationsProvider : BridgeModuleProvider {
    override val group = "notifications"

    override val catalog = NotificationsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "notify" to NotifyModule(host),
    )

    override val argSchemas = mapOf(
        "notify.post" to ArgSchema(
            stringMax = mapOf("title" to 256, "body" to 4_096, "url" to 8_192, "id" to 64, "channel" to 32, "group" to 64, "image" to 1_400_000),
            arrayMax = mapOf("actions" to 3),
        ),
        "notify.update" to ArgSchema(
            stringMax = mapOf("title" to 256, "body" to 4_096, "url" to 8_192, "id" to 64, "channel" to 32, "group" to 64, "image" to 1_400_000),
            arrayMax = mapOf("actions" to 3),
        ),
        "notify.cancel" to ArgSchema(stringMax = mapOf("id" to 64)),
        "notify.list" to ArgSchema(),
        "notify.createChannel" to ArgSchema(stringMax = mapOf("id" to 32, "name" to 40, "importance" to 16, "description" to 200)),
        "notify.deleteChannel" to ArgSchema(stringMax = mapOf("id" to 32)),
        "notify.listChannels" to ArgSchema(),
    )
}
