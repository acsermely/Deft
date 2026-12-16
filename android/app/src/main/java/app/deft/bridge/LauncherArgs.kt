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
        "files.pickTree" to ArgSchema(),
        "files.pickMedia" to ArgSchema(stringMax = mapOf("mime" to SHORT)),
        "files.listVolumes" to ArgSchema(),
        "files.listDir" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.stat" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.read" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.write" to ArgSchema(
            stringMax = mapOf("path" to DEFAULT_STRING, "content" to 512 * 1024, "base64" to 400_000),
        ),
        "files.copy" to ArgSchema(
            stringMax = mapOf("from" to DEFAULT_STRING, "to" to DEFAULT_STRING),
        ),
        "files.move" to ArgSchema(
            stringMax = mapOf("from" to DEFAULT_STRING, "to" to DEFAULT_STRING),
        ),
        "files.rename" to ArgSchema(
            stringMax = mapOf("path" to DEFAULT_STRING, "name" to SHORT),
        ),
        "files.delete" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.share" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.openWith" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "alarms.schedule" to ArgSchema(
            stringMax = mapOf("title" to SHORT, "body" to BODY, "url" to DEFAULT_STRING),
        ),
        "alarms.cancel" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "alarms.list" to ArgSchema(),
        "files.saveAs" to ArgSchema(
            stringMax = mapOf("name" to SHORT, "mime" to SHORT, "base64" to 7_000_000),
        ),
        "nfc.read" to ArgSchema(),
        "nfc.scanStart" to ArgSchema(),
        "nfc.scanStop" to ArgSchema(),
        "nfc.writeNdef" to ArgSchema(stringMax = mapOf("tagId" to SHORT), arrayMax = mapOf("records" to 16)),
        "nfc.hceRegister" to ArgSchema(arrayMax = mapOf("aids" to 16)),
        "nfc.hceUnregister" to ArgSchema(),
        "nfc.hceRespond" to ArgSchema(stringMax = mapOf("requestId" to SHORT, "base64" to 6_000)),
        "nfc.makeReadOnly" to ArgSchema(stringMax = mapOf("tagId" to SHORT)),
        "nfc.transceive" to ArgSchema(stringMax = mapOf("tagId" to SHORT, "tech" to 32, "base64" to 6_000)),
        // WebAuthn options JSON, at most 16 KiB (PasskeyPolicy.MAX_REQUEST_BYTES also counts bytes).
        "passkeys.status" to ArgSchema(),
        "passkeys.create" to ArgSchema(stringMax = mapOf("requestJson" to PasskeyPolicy.MAX_REQUEST_BYTES)),
        "passkeys.get" to ArgSchema(stringMax = mapOf("requestJson" to PasskeyPolicy.MAX_REQUEST_BYTES)),
        // Numbers are checked in LocationSpec; ids are short names.
        "location.watchBackground" to ArgSchema(stringMax = mapOf("intervalMs" to 24, "minDistanceM" to 24)),
        "location.watchStop" to ArgSchema(stringMax = mapOf("watchId" to 32)),
        "accounts.add" to ArgSchema(stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2)),
        "accounts.list" to ArgSchema(),
        "accounts.remove" to ArgSchema(stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2)),
        "accounts.requestSync" to ArgSchema(stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2)),
        "accounts.setPeriodicSync" to ArgSchema(
            stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2, "seconds" to 16),
        ),
        "accounts.listAll" to ArgSchema(),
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
