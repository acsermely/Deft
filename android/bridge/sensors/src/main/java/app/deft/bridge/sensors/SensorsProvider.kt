package app.deft.bridge.sensors

import android.content.Context
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.HostRuntime
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.StepStore
import app.deft.bridge.gen.SensorsCatalog
import app.deft.bridge.modules.SensorsModule
import app.deft.catalog.Capability

/** The `sensors` bridge module group. */
class SensorsProvider : BridgeModuleProvider {
    override val group = "sensors"

    override val catalog = SensorsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "sensors" to SensorsModule(host),
    )

    override val argSchemas = mapOf(
        "sensors.list" to ArgSchema(),
        "sensors.subscribe" to ArgSchema(stringMax = mapOf("type" to 32, "rateHz" to 8)),
        "sensors.unsubscribe" to ArgSchema(stringMax = mapOf("id" to 256)),
    )

    // --- hand-written ---

    override fun onAppCreate(app: android.app.Application) {
        // Step totals keep counting after a reboot or a process death (a no-op until an app asked once).
        StepStore.get(app).start()
    }

    override fun leftScreen(webAppId: String, context: Context) = SensorsModule.stopFor(webAppId)

    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (Capability.SENSORS in granted) return
        SensorsModule.stopFor(webAppId)
        // The shared step listener runs only while some app holds `sensors`.
        StepStore.get(context).stopIfUnheld(HostRuntime.repository)
    }
}
