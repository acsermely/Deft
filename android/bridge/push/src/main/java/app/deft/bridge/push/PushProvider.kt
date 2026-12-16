package app.deft.bridge.push

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.PushCatalog

/** The `push` bridge module group. */
class PushProvider : BridgeModuleProvider {
    override val group = "push"

    override val catalog = PushCatalog.catalog
}
