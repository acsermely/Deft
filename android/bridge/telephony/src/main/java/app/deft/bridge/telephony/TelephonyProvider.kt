package app.deft.bridge.telephony

import android.content.Intent
import app.deft.background.BackgroundTriggers
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.BulkRows
import app.deft.bridge.CallEvents
import app.deft.bridge.gen.TelephonyCatalog
import app.deft.bridge.modules.CallsModule
import app.deft.bridge.modules.TelephonyModule
import app.deft.telephony.ScreeningSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** The `telephony` bridge module group. */
class TelephonyProvider : BridgeModuleProvider {
    override val group = "telephony"

    override val catalog = TelephonyCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "telephony" to TelephonyModule(host),
        "calls" to CallsModule(),
    )

    // --- hand-written ---
    override val argSchemas = mapOf(
        "telephony.call" to ArgSchema(stringMax = mapOf("e164" to 32, "subscriptionId" to 12)),
        "telephony.listSims" to ArgSchema(),
        "telephony.blockedList" to ArgSchema(),
        "telephony.block" to ArgSchema(stringMax = mapOf("e164" to 32)),
        "telephony.unblock" to ArgSchema(stringMax = mapOf("e164" to 32)),
        "telephony.ussd" to ArgSchema(stringMax = mapOf("code" to 32, "subscriptionId" to 12)),
        "telephony.answer" to ArgSchema(),
        "telephony.reject" to ArgSchema(),
        "telephony.end" to ArgSchema(),
        "telephony.hold" to ArgSchema(),
        "telephony.dtmf" to ArgSchema(stringMax = mapOf("digit" to 1)),
        "telephony.listCalls" to ArgSchema(stringMax = mapOf("limit" to 8, "offset" to 12)),
        "telephony.deleteCall" to ArgSchema(stringMax = mapOf("id" to 256)),
        // Action and flags checked in ScreeningSpec.parseRespond.
        "calls.screenRespond" to ArgSchema(
            stringMax = mapOf(
                "callId" to ScreeningSpec.CALL_ID_MAX,
                "action" to 16, "skipLog" to 8, "skipNotification" to 8,
            ),
        ),
    )

    /** Irreversible: confirmed every time, even right after a tap. */
    override val alwaysConfirm = setOf("telephony.ussd")

    override fun confirmSummary(method: String, args: JsonObject): String? {
        fun s(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (method) {
            "telephony.call" -> "Place a call to ${s("e164")}"
            "telephony.ussd" -> "Send code ${s("code")} to your carrier"
            else -> null
        }
    }

    /** Call log lists above [BulkRows.CONFIRM_ABOVE] rows ask the user first. */
    override fun bulkNeedsConfirm(method: String, args: JsonObject): Boolean =
        method == "telephony.listCalls" &&
            BulkRows.needsConfirm(BulkRows.limit((args["limit"] as? JsonPrimitive)?.intOrNull, BulkRows.DEFAULT_LIMIT))

    /** A screening run must answer before Android's call screening deadline. */
    override fun urgentMs(trigger: String): Long? =
        if (trigger == BackgroundTriggers.SCREENING) ScreeningSpec.DEADLINE_MS else null

    /** Call events the in-call service handed to the service. */
    override suspend fun handleServiceIntent(host: BridgeHost, intent: Intent): Boolean = CallEvents.handle(host, intent)
}
