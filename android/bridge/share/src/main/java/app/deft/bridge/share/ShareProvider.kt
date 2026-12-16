package app.deft.bridge.share

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.ShareCatalog

/** The `share` bridge module group. */
class ShareProvider : BridgeModuleProvider {
    override val group = "share"

    override val catalog = ShareCatalog.catalog
}
