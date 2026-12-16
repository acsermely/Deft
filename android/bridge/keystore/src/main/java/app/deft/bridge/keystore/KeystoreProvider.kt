package app.deft.bridge.keystore

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.KeystoreCatalog

/** The `keystore` bridge module group. */
class KeystoreProvider : BridgeModuleProvider {
    override val group = "keystore"

    override val catalog = KeystoreCatalog.catalog
}
