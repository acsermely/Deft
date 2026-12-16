package app.deft.bridge.share

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.ShareCatalog
import app.deft.bridge.modules.ShareModule

/** The `share` bridge module group. */
class ShareProvider : BridgeModuleProvider {
    override val group = "share"

    override val catalog = ShareCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "intents" to ShareModule(host),
    )

    override val argSchemas = mapOf(
        "intents.readShare" to ArgSchema(stringMax = mapOf("id" to 256)),
    )
}
