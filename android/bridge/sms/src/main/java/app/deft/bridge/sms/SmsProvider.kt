package app.deft.bridge.sms

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.SmsCatalog

/** The `sms` bridge module group. */
class SmsProvider : BridgeModuleProvider {
    override val group = "sms"

    override val catalog = SmsCatalog.catalog
}
