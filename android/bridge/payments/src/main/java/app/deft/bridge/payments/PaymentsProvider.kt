package app.deft.bridge.payments

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.PaymentsCatalog

/** The `payments` bridge module group. */
class PaymentsProvider : BridgeModuleProvider {
    override val group = "payments"

    override val catalog = PaymentsCatalog.catalog
}
