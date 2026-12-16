package app.deft.bridge.pip

import app.deft.bridge.modules.PipModule
import app.deft.bridge.gen.PipCatalog
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider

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
