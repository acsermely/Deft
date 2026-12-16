package app.deft.bridge.wifi

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.WifiCatalog

/** The `wifi` bridge module group. */
class WifiProvider : BridgeModuleProvider {
    override val group = "wifi"

    override val catalog = WifiCatalog.catalog
}
