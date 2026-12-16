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
        // sms.*, telephony.*, media.query/thumbnail/read, usage, geofences, admin, calls, ime, notifications, a11y.
    )


    val alwaysConfirm: Set<String> = FlavorFeatures.alwaysConfirm

    fun confirmSummary(method: String, args: JsonObject): String? {
        fun s(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        FlavorFeatures.confirmSummary(method, args)?.let { return it }
        return when (method) {
            else -> null
        }
    }
}
