package app.deft.bridge.alarms

import android.app.Application
import android.content.Context
import app.deft.alarms.AlarmArming
import app.deft.alarms.AlarmDelivery
import app.deft.alarms.AlarmScheduler
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.HostRuntime
import app.deft.bridge.gen.AlarmsCatalog
import app.deft.bridge.modules.AlarmsModule

/** The `alarms` bridge module group. */
class AlarmsProvider : BridgeModuleProvider {
    override val group = "alarms"

    override val catalog = AlarmsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "alarms" to AlarmsModule(host),
    )

    override val argSchemas = mapOf(
        "alarms.schedule" to ArgSchema(
            stringMax = mapOf("title" to 256, "body" to 4_096, "url" to 8_192),
        ),
        "alarms.cancel" to ArgSchema(stringMax = mapOf("id" to 256)),
        "alarms.list" to ArgSchema(),
    )

    // --- hand-written ---
    override fun onAppCreate(app: Application) {
        AlarmArming.schedule = AlarmScheduler::schedule
        AlarmArming.cancel = AlarmScheduler::cancel
    }

    /** Alarms do not survive a reboot: arm the pending ones again, and deliver the ones that came due meanwhile. */
    override suspend fun onBoot(context: Context) {
        val now = System.currentTimeMillis()
        // One failing alarm does not cost the others.
        for (row in runCatching { HostRuntime.repository.pendingAlarms() }.getOrDefault(emptyList())) {
            runCatching {
                if (row.triggerAt > now) AlarmScheduler.schedule(context, row)
                else AlarmDelivery.deliver(context, row.webAppId, row.id)
            }
        }
    }
}
