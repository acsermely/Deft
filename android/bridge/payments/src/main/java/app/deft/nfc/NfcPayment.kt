package app.deft.nfc

import android.content.Context
import app.deft.bridge.BridgeOutcome
import app.deft.bridge.BridgeRequest
import app.deft.bridge.BridgeErrors
import app.deft.bridge.BridgeModule
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * `nfc.payment*`: payment-category card emulation for the app holding `nfc.hce.payment` (special, exclusive). It
 * shares the `nfc` method prefix with the `nfc` group's module.
 */
class NfcPayment(private val context: Context) : BridgeModule {
    override fun handles(method: String) = method.startsWith("nfc.payment")

    override suspend fun invoke(request: BridgeRequest): BridgeOutcome = when (request.method) {
        "nfc.paymentRegister" -> register(request)
        "nfc.paymentUnregister" -> {
            DeftPaymentApduService.clearAids(context)
            BridgeOutcome.Ok()
        }
        "nfc.paymentRespond" ->
            HceArgs.respondApdu(request) { id, bytes -> DeftPaymentApduService.respond(request.webAppId, id, bytes) }
        else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
    }

    private fun register(request: BridgeRequest): BridgeOutcome {
        val outcome = HceArgs.registerAids(request) { aids ->
            DeftPaymentApduService.cardEmulation(context)?.registerAidsForService(
                DeftPaymentApduService.component(context),
                android.nfc.cardemulation.CardEmulation.CATEGORY_PAYMENT,
                HceRouting.withPlaceholder(aids, HceRouting.PAYMENT_PLACEHOLDER_AID),
            )
        }
        if (outcome !is BridgeOutcome.Ok) return outcome
        // Android only routes payment AIDs to the default payment app; say whether that is us.
        val isDefault = DeftPaymentApduService.isDefault(context)
        val result = buildJsonObject {
            (outcome.value as? JsonObject)?.forEach { (k, v) -> put(k, v) }
            put("isDefault", JsonPrimitive(isDefault))
        }
        return BridgeOutcome.Ok(result)
    }
}
