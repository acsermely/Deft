package app.deft.bridge.tiles

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.TilesCatalog

/** The `tiles` bridge module group. */
class TilesProvider : BridgeModuleProvider {
    override val group = "tiles"

    override val catalog = TilesCatalog.catalog
}
