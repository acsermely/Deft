package app.barebone.bridge.ime

import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.ImeCatalog

/** The `ime` bridge module group. */
class ImeProvider : BridgeModuleProvider {
    override val group = "ime"

    override val catalog = ImeCatalog.catalog
}
