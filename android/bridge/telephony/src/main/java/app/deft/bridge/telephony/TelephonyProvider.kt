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
        // One module serves android.calls.*, android.calllog.* and android.telephony.ussd; call screening's answer
        // (android.calls.screenRespond) is its own module, picked by [CallsModule.handles].
        "android.calls" to CallsModule(),
        *TelephonyModule(host).let { m -> arrayOf("android.calls" to m, "android.calllog" to m, "android.telephony" to m) },
    )

    // --- hand-written ---
    override val argSchemas = mapOf(
        "android.calls.place" to ArgSchema(stringMax = mapOf("e164" to 32, "subscriptionId" to 12)),
        "android.calls.listSims" to ArgSchema(),
        "android.calls.blockedList" to ArgSchema(),
        "android.calls.block" to ArgSchema(stringMax = mapOf("e164" to 32)),
        "android.calls.unblock" to ArgSchema(stringMax = mapOf("e164" to 32)),
        "android.telephony.ussd" to ArgSchema(stringMax = mapOf("code" to 32, "subscriptionId" to 12)),
        "android.calls.answer" to ArgSchema(),
        "android.calls.reject" to ArgSchema(),
        "android.calls.end" to ArgSchema(),
        "android.calls.hold" to ArgSchema(),
        "android.calls.dtmf" to ArgSchema(stringMax = mapOf("digit" to 1)),
        "android.calllog.list" to ArgSchema(stringMax = mapOf("limit" to 8, "offset" to 12)),
        "android.calllog.delete" to ArgSchema(stringMax = mapOf("id" to 256)),
        // Action and flags checked in ScreeningSpec.parseRespond.
        "android.calls.screenRespond" to ArgSchema(
            stringMax = mapOf(
                "callId" to ScreeningSpec.CALL_ID_MAX,
                "action" to 16, "skipLog" to 8, "skipNotification" to 8,
            ),
        ),
    )

    /** Irreversible: confirmed every time, even right after a tap. */
    override val alwaysConfirm = setOf("android.telephony.ussd")

    override fun confirmSummary(method: String, args: JsonObject): String? {
        fun s(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (method) {
            "android.calls.place" -> "Place a call to ${s("e164")}"
            "android.telephony.ussd" -> "Send code ${s("code")} to your carrier"
            else -> null
        }
    }

    /** Call log lists above [BulkRows.CONFIRM_ABOVE] rows ask the user first. */
    override fun bulkNeedsConfirm(method: String, args: JsonObject): Boolean =
        method == "android.calllog.list" &&
            BulkRows.needsConfirm(BulkRows.limit((args["limit"] as? JsonPrimitive)?.intOrNull, BulkRows.DEFAULT_LIMIT))

    /** A screening run must answer before Android's call screening deadline. */
    override fun urgentMs(trigger: String): Long? =
        if (trigger == BackgroundTriggers.SCREENING) ScreeningSpec.DEADLINE_MS else null

    /** Call events the in-call service handed to the service. */
    override suspend fun handleServiceIntent(host: BridgeHost, intent: Intent): Boolean = CallEvents.handle(host, intent)
}
