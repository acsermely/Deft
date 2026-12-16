package app.deft.bridge.ime

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.ImeCatalog

/** The `ime` bridge module group. */
class ImeProvider : BridgeModuleProvider {
    override val group = "ime"

    override val catalog = ImeCatalog.catalog
}
