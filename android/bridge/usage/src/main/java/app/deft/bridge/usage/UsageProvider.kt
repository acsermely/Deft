package app.deft.bridge.usage

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.UsageCatalog

/** The `usage` bridge module group. */
class UsageProvider : BridgeModuleProvider {
    override val group = "usage"

    override val catalog = UsageCatalog.catalog
}
