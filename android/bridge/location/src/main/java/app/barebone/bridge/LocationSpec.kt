package app.barebone.bridge

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull

/**
 * `location.watchBackground` argument rules, the `location.fix` payload, the foreground-session
 * rule and the GPS/network fix filter. Pure, unit tested; the Android side is
 * `location.BackgroundLocation` and `bridge.modules.LocationModule`.
 */
object LocationSpec {
    const val MIN_INTERVAL_MS = 10_000L
    const val MAX_INTERVAL_MS = 3_600_000L
    const val MAX_MIN_DISTANCE_M = 100_000.0
    const val MAX_WATCHES = 4

    data class Watch(val intervalMs: Long, val minDistanceM: Float)

    sealed class Parsed<out T> {
        data class Ok<T>(val value: T) : Parsed<T>()
        data class Bad(val message: String) : Parsed<Nothing>()
    }

    /** A JSON number (not a numeric string), or null when absent or not a number. */
    private fun number(args: JsonObject, key: String): Double? {
        val p = args[key] as? JsonPrimitive ?: return null
        if (p.isString) return null
        return p.doubleOrNull?.takeIf { it.isFinite() }
    }

    private fun present(args: JsonObject, key: String) = args[key] != null && args[key] !is JsonNull

    /** `location.watchBackground {intervalMs ≥ 10000, minDistanceM?}`. */
    fun parseWatch(args: JsonObject): Parsed<Watch> {
        val interval = number(args, "intervalMs")
            ?: return Parsed.Bad("intervalMs must be a number")
        if (interval < MIN_INTERVAL_MS || interval > MAX_INTERVAL_MS) {
            return Parsed.Bad("intervalMs must be from $MIN_INTERVAL_MS to $MAX_INTERVAL_MS")
        }
        var distance = 0.0
        if (present(args, "minDistanceM")) {
            distance = number(args, "minDistanceM") ?: return Parsed.Bad("minDistanceM must be a number")
            if (distance < 0 || distance > MAX_MIN_DISTANCE_M) {
                return Parsed.Bad("minDistanceM must be from 0 to ${MAX_MIN_DISTANCE_M.toLong()}")
            }
        }
        return Parsed.Ok(Watch(interval.toLong(), distance.toFloat()))
    }

    // ---- payloads ----

    /** A location fix as Android reports it; optional fields are null when the provider has none. */
    data class Fix(
        val lat: Double,
        val lng: Double,
        val accuracy: Float?,
        val altitude: Double?,
        val speed: Float?,
        val bearing: Float?,
        val time: Long,
        val provider: String,
    )

    /** `location.fix` payload. */
    fun fixPayload(watchId: String, fix: Fix): String = buildJsonObject {
        put("watchId", JsonPrimitive(watchId))
        put("lat", JsonPrimitive(fix.lat))
        put("lng", JsonPrimitive(fix.lng))
        put("accuracy", fix.accuracy?.let { JsonPrimitive(it) } ?: JsonNull)
        fix.altitude?.let { put("altitude", JsonPrimitive(it)) }
        fix.speed?.let { put("speed", JsonPrimitive(it)) }
        fix.bearing?.let { put("bearing", JsonPrimitive(it)) }
        put("time", JsonPrimitive(fix.time))
        put("provider", JsonPrimitive(fix.provider))
    }.toString()

    /**
     * Whether a fix from [provider] at [now] is passed on, given the last GPS fix time
     * ([lastGpsAt], 0 for none). GPS always is; a network fix only when GPS has been silent for
     * two intervals, so the app does not get two fixes for every interval.
     */
    fun acceptFix(provider: String, now: Long, lastGpsAt: Long, intervalMs: Long): Boolean {
        if (provider == GPS) return true
        return lastGpsAt == 0L || now - lastGpsAt >= 2 * intervalMs
    }

    /**
     * `location.watchBackground` runs only inside the same app's `foreground.start {type: "location"}`
     * session: Android lets a foreground service of that type read location while the app is not
     * on screen, which is why no "Allow all the time" permission is needed. Null when the
     * session is [running] with the location type, else the error message.
     */
    fun sessionError(running: Boolean, isLocationType: Boolean): String? =
        if (running && isLocationType) null else NO_FGS

    const val NO_FGS = "start a location foreground session first (foreground.start type location)"

    const val GPS = "gps"
    const val NETWORK = "network"
}
