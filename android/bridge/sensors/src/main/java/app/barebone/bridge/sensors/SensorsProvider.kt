package app.barebone.bridge.sensors

import android.content.Context
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.HostRuntime
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.StepStore
import app.barebone.bridge.gen.SensorsCatalog
import app.barebone.bridge.modules.SensorsModule
import app.barebone.catalog.Capability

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

    // Step batching follows whether the home screen is in front (StepStore).
    override fun homeVisible(context: Context, visible: Boolean) = StepStore.get(context).setHomeVisible(visible)

    override fun leftScreen(webAppId: String, context: Context) = SensorsModule.stopFor(webAppId)

    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (Capability.SENSORS in granted) return
        SensorsModule.stopFor(webAppId)
        // The shared step listener runs only while some app holds `sensors`.
        StepStore.get(context).stopIfUnheld(HostRuntime.repository)
    }
}
