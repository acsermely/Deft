package app.barebone.bridge.dnd

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.DndCatalog
import app.barebone.bridge.modules.DndModule

/** The `dnd` bridge module group. */
class DndProvider : BridgeModuleProvider {
    override val group = "dnd"

    override val catalog = DndCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "dnd" to DndModule(host),
    )

    override val argSchemas = mapOf(
        "dnd.state" to ArgSchema(),
        "dnd.set" to ArgSchema(stringMax = mapOf("filter" to 16)),
        "dnd.requestAccess" to ArgSchema(),
    )
}
