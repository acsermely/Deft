package app.deft.bridge.passkeys

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.PasskeysCatalog

/** The `passkeys` bridge module group. */
class PasskeysProvider : BridgeModuleProvider {
    override val group = "passkeys"

    override val catalog = PasskeysCatalog.catalog
}
