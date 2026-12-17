package app.barebone.bridge.share

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.ShareCatalog
import app.barebone.bridge.modules.ShareModule

/** The `share` bridge module group. */
class ShareProvider : BridgeModuleProvider {
    override val group = "share"

    override val catalog = ShareCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "share" to ShareModule(host),
    )

    override val argSchemas = mapOf(
        "share.read" to ArgSchema(stringMax = mapOf("id" to 256)),
    )
}
