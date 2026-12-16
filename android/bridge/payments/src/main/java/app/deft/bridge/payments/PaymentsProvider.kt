package app.deft.bridge.payments

import android.content.Context
import android.content.Intent
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.HostRuntime
import app.deft.bridge.gen.PaymentsCatalog
import app.deft.catalog.Capability
import app.deft.nfc.DeftPaymentApduService
import app.deft.nfc.NfcPayment
import app.deft.special.SystemAccess

/** The `payments` bridge module group: tap to pay (`nfc.hce.payment`), under the `nfc` method prefix. */
class PaymentsProvider : BridgeModuleProvider {
    override val group = "payments"

    override val catalog = PaymentsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "nfc" to NfcPayment(host),
    )

    override val argSchemas = mapOf(
        "nfc.paymentRegister" to ArgSchema(arrayMax = mapOf("aids" to 16)),
        "nfc.paymentUnregister" to ArgSchema(),
        "nfc.paymentRespond" to ArgSchema(stringMax = mapOf("requestId" to 256, "base64" to 6_000)),
    )

    override fun systemAccessGranted(context: Context, access: SystemAccess): Boolean? =
        if (access == SystemAccess.PAYMENT_DEFAULT) DeftPaymentApduService.isDefault(context) else null

    override fun systemAccessRequestIntent(context: Context, access: SystemAccess): Intent? =
        if (access == SystemAccess.PAYMENT_DEFAULT) DeftPaymentApduService.requestDefaultIntent(context) else null

    /** With no payment holder its AIDs go now, not only in the later role sync. */
    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (HostRuntime.repository.paymentHolderId() == null) runCatching { DeftPaymentApduService.clearAids(context) }
    }

    /**
     * With no payment holder, the last holder's AIDs go, so a later holder never gets commands for AIDs it did not
     * register (Android keeps dynamic AIDs across restarts). Runs before the service component is switched off.
     */
    override suspend fun onRoleSync(context: Context, held: Set<String>) {
        if (Capability.NFC_HCE_PAYMENT.exclusiveGroup !in held) runCatching { DeftPaymentApduService.clearAids(context) }
    }
}
