package app.barebone.bridge.sms

import android.content.Intent
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.BulkRows
import app.barebone.bridge.SmsEvents
import app.barebone.bridge.gen.SmsCatalog
import app.barebone.bridge.modules.SmsModule
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** The `sms` bridge module group. */
class SmsProvider : BridgeModuleProvider {
    override val group = "sms"

    override val catalog = SmsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "android.sms" to SmsModule(host),
    )

    // --- hand-written ---
    override val argSchemas = mapOf(
        "android.sms.listThreads" to ArgSchema(stringMax = mapOf("limit" to 8, "offset" to 12)),
        "android.sms.listMessages" to ArgSchema(stringMax = mapOf("threadId" to SHORT, "limit" to 8, "offset" to 12)),
        "android.sms.send" to ArgSchema(
            stringMax = mapOf("to" to 32, "body" to BODY, "subscriptionId" to 12),
        ),
        "android.sms.sendMms" to ArgSchema(
            stringMax = mapOf("to" to 32, "body" to BODY, "data" to 400_000, "mime" to 80),
        ),
        "android.sms.markRead" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "android.sms.delete" to ArgSchema(stringMax = mapOf("id" to SHORT)),
    )

    override fun confirmSummary(method: String, args: JsonObject): String? {
        fun s(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (method) {
            "android.sms.send" -> "Send SMS to ${s("to")}:\n${s("body")}"
            "android.sms.sendMms" -> "Send MMS to ${s("to")}\n${s("body")}"
            else -> null
        }
    }

    /** List calls that ask the user first above [BulkRows.CONFIRM_ABOVE] rows, with their default limit. */
    override fun bulkNeedsConfirm(method: String, args: JsonObject): Boolean {
        val default = when (method) {
            "android.sms.listThreads" -> 100
            "android.sms.listMessages" -> BulkRows.DEFAULT_LIMIT
            else -> return false
        }
        return BulkRows.needsConfirm(BulkRows.limit((args["limit"] as? JsonPrimitive)?.intOrNull, default))
    }

    /** Incoming SMS and MMS and compose requests the receivers handed to the service. */
    override suspend fun handleServiceIntent(host: BridgeHost, intent: Intent): Boolean = SmsEvents.handle(host, intent)

    private companion object {
        const val SHORT = 256
        const val BODY = 4_096
    }
}
