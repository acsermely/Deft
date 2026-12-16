package app.deft.bridge.sms

import android.content.Intent
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.BulkRows
import app.deft.bridge.SmsEvents
import app.deft.bridge.gen.SmsCatalog
import app.deft.bridge.modules.SmsModule
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** The `sms` bridge module group. */
class SmsProvider : BridgeModuleProvider {
    override val group = "sms"

    override val catalog = SmsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "sms" to SmsModule(host),
    )

    // --- hand-written ---
    override val argSchemas = mapOf(
        "sms.listThreads" to ArgSchema(stringMax = mapOf("limit" to 8, "offset" to 12)),
        "sms.listMessages" to ArgSchema(stringMax = mapOf("threadId" to SHORT, "limit" to 8, "offset" to 12)),
        "sms.send" to ArgSchema(
            stringMax = mapOf("to" to 32, "body" to BODY, "subscriptionId" to 12),
        ),
        "sms.sendMms" to ArgSchema(
            stringMax = mapOf("to" to 32, "body" to BODY, "base64" to 400_000, "mime" to 80),
        ),
        "sms.markRead" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "sms.delete" to ArgSchema(stringMax = mapOf("id" to SHORT)),
    )

    override fun confirmSummary(method: String, args: JsonObject): String? {
        fun s(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (method) {
            "sms.send" -> "Send SMS to ${s("to")}:\n${s("body")}"
            "sms.sendMms" -> "Send MMS to ${s("to")}\n${s("body")}"
            else -> null
        }
    }

    /** List calls that ask the user first above [BulkRows.CONFIRM_ABOVE] rows, with their default limit. */
    override fun bulkNeedsConfirm(method: String, args: JsonObject): Boolean {
        val default = when (method) {
            "sms.listThreads" -> 100
            "sms.listMessages" -> BulkRows.DEFAULT_LIMIT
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
