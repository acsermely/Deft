package app.deft.bridge.dnd

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.DndCatalog
import app.deft.bridge.modules.DndModule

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
