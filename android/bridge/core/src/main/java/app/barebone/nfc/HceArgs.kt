package app.barebone.nfc

import android.util.Base64
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.jsonArg
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/** The argument checks card emulation shares: `nfc.hceRegister` / `nfc.hceRespond` and the payment ones. */
object HceArgs {
    fun registerAids(request: BridgeRequest, register: (List<String>) -> Boolean?): BridgeOutcome {
        val raw = (request.args["aids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "aids must be an array of hex strings")
        val aids = app.barebone.nfc.HceRouting.validAids(raw)
            .getOrElse { return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, it.message ?: "invalid AIDs") }
        val ok = runCatching { register(aids) }.getOrDefault(false)
            ?: return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "This phone has no NFC card emulation")
        return if (ok) BridgeOutcome.Ok(buildJsonObject { put("aids", buildJsonArray { aids.forEach { add(JsonPrimitive(it)) } }) })
        else BridgeOutcome.Err(BridgeErrors.FAILED, "Android refused the AIDs")
    }

    /** `{requestId, data}` checked, then handed to [respond] (false: unknown, expired or not this app's). */
    fun respondApdu(request: BridgeRequest, respond: (String, ByteArray) -> Boolean): BridgeOutcome {
        val requestId = jsonArg(request.args, "requestId") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "requestId required")
        val bytes = app.barebone.bridge.BridgeBytes.read(request.args["data"])
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "data (the response bytes) required")
        if (bytes.size < app.barebone.nfc.HceRouting.MIN_RESPONSE_BYTES) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "a response ends with a 2-byte status word")
        }
        return if (respond(requestId, bytes)) BridgeOutcome.Ok()
        else BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "unknown or expired requestId")
    }

}
