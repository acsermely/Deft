package app.deft.nfc

import android.content.Context
import app.deft.bridge.BridgeOutcome
import app.deft.bridge.BridgeRequest
import app.deft.bridge.modules.NfcModule
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Full build: payment-category card emulation for the app holding `nfc.hce.payment` (special, exclusive). */
object NfcPayment {
    fun method(module: NfcModule, context: Context, request: BridgeRequest): BridgeOutcome? = when (request.method) {
        "nfc.paymentRegister" -> register(module, context, request)
        "nfc.paymentUnregister" -> {
            DeftPaymentApduService.clearAids(context)
            BridgeOutcome.Ok()
        }
        "nfc.paymentRespond" ->
            module.respondApdu(request) { id, bytes -> DeftPaymentApduService.respond(request.webAppId, id, bytes) }
        else -> null
    }

    private fun register(module: NfcModule, context: Context, request: BridgeRequest): BridgeOutcome {
        val outcome = module.registerAids(request) { aids ->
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
