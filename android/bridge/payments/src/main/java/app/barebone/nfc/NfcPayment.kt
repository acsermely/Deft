package app.barebone.nfc

import android.content.Context
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * `android.nfc.payment.*`: payment-category card emulation for the app holding `android.nfc.payment` (special, exclusive). It
 * shares the `nfc` method prefix with the `nfc` group's module.
 */
class NfcPayment(private val context: Context) : BridgeModule {

    override suspend fun invoke(request: BridgeRequest): BridgeOutcome = when (request.method) {
        "android.nfc.payment.register" -> register(request)
        "android.nfc.payment.unregister" -> {
            BarebonePaymentApduService.clearAids(context)
            BridgeOutcome.Ok()
        }
        "android.nfc.payment.respond" ->
            HceArgs.respondApdu(request) { id, bytes -> BarebonePaymentApduService.respond(request.webAppId, id, bytes) }
        else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
    }

    private fun register(request: BridgeRequest): BridgeOutcome {
        val outcome = HceArgs.registerAids(request) { aids ->
            BarebonePaymentApduService.cardEmulation(context)?.registerAidsForService(
                BarebonePaymentApduService.component(context),
                android.nfc.cardemulation.CardEmulation.CATEGORY_PAYMENT,
                HceRouting.withPlaceholder(aids, HceRouting.PAYMENT_PLACEHOLDER_AID),
            )
        }
        if (outcome !is BridgeOutcome.Ok) return outcome
        // Android only routes payment AIDs to the default payment app; say whether that is us.
        val isDefault = BarebonePaymentApduService.isDefault(context)
        val result = buildJsonObject {
            (outcome.value as? JsonObject)?.forEach { (k, v) -> put(k, v) }
            put("isDefault", JsonPrimitive(isDefault))
        }
        return BridgeOutcome.Ok(result)
    }
}
