package app.deft.bridge.telephony

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.TelephonyCatalog

/** The `telephony` bridge module group. */
class TelephonyProvider : BridgeModuleProvider {
    override val group = "telephony"

    override val catalog = TelephonyCatalog.catalog
}
