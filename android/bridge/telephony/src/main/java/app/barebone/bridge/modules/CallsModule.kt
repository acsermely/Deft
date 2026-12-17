package app.barebone.bridge.modules

import app.barebone.bridge.HostRuntime
import android.os.SystemClock
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.telephony.BareboneCallScreeningService
import app.barebone.telephony.ScreeningRegistry
import app.barebone.telephony.ScreeningSpec
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// DEVICE-UNCHECKED (telephony extras (call screening, blocked numbers, SIM choice, USSD)): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: a spam-blocker sample rejects a listed number; SIM choice and a safe USSD code work.
// Remove this note once checked.
/**
 * `android.calls.*` (SPECIAL exclusive `android.calls.screen`): the holder's answer to a
 * `android.calls.screening` event. Opens no screen, so background runs may call it. Only the app the call
 * was sent to may answer it, once, within [ScreeningSpec.DEADLINE_MS]; a late or unknown answer
 * returns `{applied: false}` and changes nothing (the call has already rung as usual).
 */
class CallsModule : BridgeModule {
    override fun handles(method: String) = method == "android.calls.screenRespond"

    override suspend fun invoke(request: BridgeRequest): BridgeOutcome = when (request.method) {
        "android.calls.screenRespond" -> respond(request)
        else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
    }

    private suspend fun respond(request: BridgeRequest): BridgeOutcome {
        if (HostRuntime.repository.specialHolder(BareboneCallScreeningService.GROUP) != request.webAppId) {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "android.calls.screen is revoked")
        }
        val parsed = ScreeningSpec.parseRespond(request.args)
        val callId = parsed.callId
        val decision = parsed.decision
        if (callId == null || decision == null) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, parsed.error ?: "invalid answer")
        }
        val reply = BareboneCallScreeningService.registry.respond(request.webAppId, callId, decision, SystemClock.elapsedRealtime())
        val applied = reply == ScreeningRegistry.Reply.APPLIED
        return BridgeOutcome.Ok(
            buildJsonObject { put("applied", applied) },
            metadata = buildJsonObject {
                put("action", decision.action.id)
                put("applied", applied)
                if (reply == ScreeningRegistry.Reply.LATE) put("late", true)
            }.toString(),
        )
    }
}
