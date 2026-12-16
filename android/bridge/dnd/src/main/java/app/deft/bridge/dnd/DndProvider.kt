package app.deft.bridge.dnd

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.DndCatalog

/** The `dnd` bridge module group. */
class DndProvider : BridgeModuleProvider {
    override val group = "dnd"

    override val catalog = DndCatalog.catalog
}
