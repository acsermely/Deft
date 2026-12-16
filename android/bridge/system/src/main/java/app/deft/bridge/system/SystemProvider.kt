package app.deft.bridge.system

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.SystemCatalog
import app.deft.bridge.modules.DeviceModule
import app.deft.bridge.modules.SystemStatsModule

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
