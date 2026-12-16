package app.deft.bridge.nfc

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.NfcCatalog

/** The `nfc` bridge module group. */
class NfcProvider : BridgeModuleProvider {
    override val group = "nfc"

    override val catalog = NfcCatalog.catalog
}
