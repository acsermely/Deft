package app.barebone.bridge.pip

import app.barebone.bridge.modules.PipModule
import app.barebone.bridge.gen.PipCatalog
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider

/** The `pip` bridge module: picture-in-picture for the app on screen. */
class PipProvider : BridgeModuleProvider {
    override val group = "pip"

    override val catalog = PipCatalog.catalog

    override fun modules(host: BridgeHost) = listOf("pip" to PipModule())

    override val argSchemas = mapOf(
        "pip.enter" to ArgSchema(stringMax = mapOf("aspect" to 8)),
        "pip.setAuto" to ArgSchema(stringMax = mapOf("on" to 8, "aspect" to 8)),
    )
}
