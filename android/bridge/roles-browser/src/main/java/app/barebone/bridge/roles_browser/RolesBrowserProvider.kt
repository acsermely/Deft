package app.barebone.bridge.roles_browser

import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.RolesBrowserCatalog

/** The `roles-browser` bridge module group. */
class RolesBrowserProvider : BridgeModuleProvider {
    override val group = "roles-browser"

    override val catalog = RolesBrowserCatalog.catalog
}
