package app.deft.bridge.system

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.SystemCatalog

/** The `system` bridge module group. */
class SystemProvider : BridgeModuleProvider {
    override val group = "system"

    override val catalog = SystemCatalog.catalog
}
