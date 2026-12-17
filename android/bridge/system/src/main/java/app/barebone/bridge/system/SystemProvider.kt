package app.barebone.bridge.system

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.SystemCatalog
import app.barebone.bridge.modules.DeviceModule
import app.barebone.bridge.modules.SystemStatsModule

/** The `system` bridge module group. */
class SystemProvider : BridgeModuleProvider {
    override val group = "system"

    override val catalog = SystemCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "system" to SystemStatsModule(host),
        "device" to DeviceModule(host),
    )

    override val argSchemas = mapOf(
        "device.id" to ArgSchema(),
    )
}
