package app.deft.bridge.apps

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.AppsCatalog

/** The `apps` bridge module group. */
class AppsProvider : BridgeModuleProvider {
    override val group = "apps"

    override val catalog = AppsCatalog.catalog
}
