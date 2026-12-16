package app.deft.bridge.admin

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.AdminCatalog

/** The `admin` bridge module group. */
class AdminProvider : BridgeModuleProvider {
    override val group = "admin"

    override val catalog = AdminCatalog.catalog
}
