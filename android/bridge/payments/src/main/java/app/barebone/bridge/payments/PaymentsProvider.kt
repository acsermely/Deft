package app.barebone.bridge.payments

import android.content.Context
import android.content.Intent
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.HostRuntime
import app.barebone.bridge.gen.PaymentsCatalog
import app.barebone.catalog.Capability
import app.barebone.nfc.BarebonePaymentApduService
import app.barebone.nfc.NfcPayment
import app.barebone.special.SystemAccess

/** The `payments` bridge module group: tap to pay (`android.nfc.payment`), under the `android.nfc` method prefix. */
class PaymentsProvider : BridgeModuleProvider {
    override val group = "payments"

    override val catalog = PaymentsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "android.nfc" to NfcPayment(host),
    )

    override val argSchemas = mapOf(
        "android.nfc.payment.register" to ArgSchema(arrayMax = mapOf("aids" to 16)),
        "android.nfc.payment.unregister" to ArgSchema(),
        "android.nfc.payment.respond" to ArgSchema(stringMax = mapOf("requestId" to 256, "data" to 6_000)),
    )

    override fun systemAccessGranted(context: Context, access: SystemAccess): Boolean? =
        if (access == SystemAccess.PAYMENT_DEFAULT) BarebonePaymentApduService.isDefault(context) else null

    override fun systemAccessRequestIntent(context: Context, access: SystemAccess): Intent? =
        if (access == SystemAccess.PAYMENT_DEFAULT) BarebonePaymentApduService.requestDefaultIntent(context) else null

    /** With no payment holder its AIDs go now, not only in the later role sync. */
    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (HostRuntime.repository.paymentHolderId() == null) runCatching { BarebonePaymentApduService.clearAids(context) }
    }

    /**
     * With no payment holder, the last holder's AIDs go, so a later holder never gets commands for AIDs it did not
     * register (Android keeps dynamic AIDs across restarts). Runs before the service component is switched off.
     */
    override suspend fun onRoleSync(context: Context, held: Set<String>) {
        if (Capability.NFC_HCE_PAYMENT.exclusiveGroup !in held) runCatching { BarebonePaymentApduService.clearAids(context) }
    }
}
