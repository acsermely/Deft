package app.deft.bridge

import app.deft.flavor.FlavorFeatures
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The argument limits and confirm texts that have not moved into a bridge module yet (see LauncherProvider). */
object LauncherArgs {
    private const val SHORT = 256
    private const val BODY = 4_096
    private const val DEFAULT_STRING = 8_192

    val schemas: Map<String, ArgSchema> = FlavorFeatures.argSchemas + mapOf(
        "nfc.read" to ArgSchema(),
        "nfc.scanStart" to ArgSchema(),
        "nfc.scanStop" to ArgSchema(),
        "nfc.writeNdef" to ArgSchema(stringMax = mapOf("tagId" to SHORT), arrayMax = mapOf("records" to 16)),
        "nfc.hceRegister" to ArgSchema(arrayMax = mapOf("aids" to 16)),
        "nfc.hceUnregister" to ArgSchema(),
        "nfc.hceRespond" to ArgSchema(stringMax = mapOf("requestId" to SHORT, "base64" to 6_000)),
        "nfc.makeReadOnly" to ArgSchema(stringMax = mapOf("tagId" to SHORT)),
        "nfc.transceive" to ArgSchema(stringMax = mapOf("tagId" to SHORT, "tech" to 32, "base64" to 6_000)),
        // Numbers are checked in LocationSpec; ids are short names.
        "location.watchBackground" to ArgSchema(stringMax = mapOf("intervalMs" to 24, "minDistanceM" to 24)),
        "location.watchStop" to ArgSchema(stringMax = mapOf("watchId" to 32)),
        // sms.*, telephony.*, media.query/thumbnail/read, usage, geofences, admin, calls, ime, notifications, a11y.
    )


    val alwaysConfirm: Set<String> = setOf("nfc.makeReadOnly") + FlavorFeatures.alwaysConfirm

    fun confirmSummary(method: String, args: JsonObject): String? {
        fun s(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        FlavorFeatures.confirmSummary(method, args)?.let { return it }
        return when (method) {
            "nfc.makeReadOnly" -> "Lock this NFC tag read-only. This cannot be undone."
            else -> null
        }
    }
}
