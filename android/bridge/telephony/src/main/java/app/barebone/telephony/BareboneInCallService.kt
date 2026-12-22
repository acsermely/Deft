package app.barebone.telephony

import android.telecom.Call
import android.telecom.InCallService
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.concurrent.CopyOnWriteArrayList

class BareboneInCallService : InCallService() {
    override fun onCallAdded(call: Call) {
        CallsState.add(call)
        call.registerCallback(callback)
        val details = call.details
        if (details.callDirection == Call.Details.DIRECTION_INCOMING &&
            details.state == Call.STATE_RINGING
        ) {
            val handle = details.handle?.schemeSpecificPart.orEmpty()
            val e164 = if (TelephonyBridge.isSafeE164(handle)) handle else ""
            val visible = if (handle.any { it == '*' || it == '#' }) "" else handle
            app.barebone.bridge.CallEvents.telephonyEvent(
                applicationContext,
                "android.calls.incoming",
                buildJsonObject {
                    put("handle", JsonPrimitive(visible))
                    put("e164", JsonPrimitive(e164))
                }.toString(),
            )
        }
        emitState(call)
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callback)
        CallsState.remove(call)
        app.barebone.bridge.CallEvents.telephonyEvent(applicationContext, "android.calls.ended", "{}")
    }

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            emitState(call)
        }
    }

    private fun emitState(call: Call) {
        app.barebone.bridge.CallEvents.telephonyEvent(
            applicationContext,
            "android.calls.state",
            buildJsonObject {
                put("state", JsonPrimitive(stateName(call.state)))
            }.toString(),
        )
    }

    private fun stateName(state: Int): String = when (state) {
        Call.STATE_NEW -> "new"
        Call.STATE_RINGING -> "ringing"
        Call.STATE_DIALING -> "dialing"
        Call.STATE_ACTIVE -> "active"
        Call.STATE_HOLDING -> "holding"
        Call.STATE_DISCONNECTED -> "disconnected"
        Call.STATE_CONNECTING -> "connecting"
        Call.STATE_DISCONNECTING -> "disconnecting"
        Call.STATE_SELECT_PHONE_ACCOUNT -> "select_account"
        Call.STATE_PULLING_CALL -> "pulling"
        else -> "unknown"
    }
}

/** Which call an action on the call in progress means: never a ringing one while another is going on. */
object OngoingCall {
    /** The index in [states] to act on, trying [first] in order, then a ringing call, then the newest. */
    fun index(states: List<Int>, first: List<Int> = TALKING + Call.STATE_HOLDING): Int? {
        for (wanted in first + Call.STATE_RINGING) states.indexOf(wanted).takeIf { it >= 0 }?.let { return it }
        return states.indices.lastOrNull()
    }

    val TALKING = listOf(Call.STATE_ACTIVE, Call.STATE_DIALING, Call.STATE_CONNECTING)
}

object CallsState {
    private val calls = CopyOnWriteArrayList<Call>()

    fun add(call: Call) {
        if (!calls.contains(call)) calls.add(call)
    }

    fun remove(call: Call) {
        calls.remove(call)
    }

    /** The call in progress, for hanging up, keypad tones and hold; [pick] is for answering and rejecting. */
    fun ongoing(held: Boolean = false): Call? {
        val now = calls.toList()
        val first = if (held) listOf(Call.STATE_HOLDING) + OngoingCall.TALKING else OngoingCall.TALKING + Call.STATE_HOLDING
        return OngoingCall.index(now.map { it.state }, first)?.let { now[it] }
    }

    fun pick(): Call? {
        calls.firstOrNull { it.state == Call.STATE_RINGING }?.let { return it }
        calls.firstOrNull {
            it.state == Call.STATE_ACTIVE || it.state == Call.STATE_HOLDING ||
                it.state == Call.STATE_DIALING || it.state == Call.STATE_CONNECTING
        }?.let { return it }
        return calls.lastOrNull()
    }
}

/** Shared dialer-role helpers for TelephonyModule (avoids circular imports). */
object TelephonyBridge {
    fun isSafeE164(number: String): Boolean {
        if (number.any { it == '*' || it == '#' }) return false
        return Regex("^\\+[1-9]\\d{6,14}$").matches(number) ||
            Regex("^\\d{7,15}$").matches(number)
    }
}
