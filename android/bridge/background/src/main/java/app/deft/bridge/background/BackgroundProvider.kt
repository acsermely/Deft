package app.deft.bridge.background

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.BackgroundCatalog

/** The `background` bridge module group. */
class BackgroundProvider : BridgeModuleProvider {
    override val group = "background"

    override val catalog = BackgroundCatalog.catalog
}
