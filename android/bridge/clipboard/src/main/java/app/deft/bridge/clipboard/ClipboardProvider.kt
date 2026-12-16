package app.deft.bridge.clipboard

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.ClipboardCatalog

/** The `clipboard` bridge module group. */
class ClipboardProvider : BridgeModuleProvider {
    override val group = "clipboard"

    override val catalog = ClipboardCatalog.catalog
}
