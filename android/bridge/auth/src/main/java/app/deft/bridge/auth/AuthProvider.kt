package app.deft.bridge.auth

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.AuthCatalog

/** The `auth` bridge module group. */
class AuthProvider : BridgeModuleProvider {
    override val group = "auth"

    override val catalog = AuthCatalog.catalog
}
