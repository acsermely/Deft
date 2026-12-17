package app.barebone.bridge

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Base64

/**
 * Binary on the bridge. A page passes and gets `ArrayBuffer` / `Uint8Array`, never base64: the JS client sends
 * each one as `{"$bytes": "<base64>"}` and turns that object back into a `Uint8Array` in results and events. The
 * base64 is only the wire form between the client and the host, so modules read and write it with these helpers.
 * Catalog fields of this kind have the type `bytes`.
 */
object BridgeBytes {
    const val KEY = "\$bytes"

    /** The wire form of [bytes]. */
    fun json(bytes: ByteArray): JsonObject = wrap(Base64.getEncoder().encodeToString(bytes))

    /** The wire form of bytes that are already base64 ([base64] must be standard base64). */
    fun wrap(base64: String): JsonObject = JsonObject(mapOf(KEY to JsonPrimitive(base64)))

    /** The base64 inside a `{"$bytes"}` value; null for anything else (a plain string is not bytes). */
    fun base64(value: JsonElement?): String? {
        val obj = value as? JsonObject ?: return null
        if (obj.size != 1) return null
        return (obj[KEY] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }

    /** The bytes of a `{"$bytes"}` value; null when it is missing, not that shape, or not valid base64. */
    fun read(value: JsonElement?): ByteArray? =
        base64(value)?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }

    /** Whether [value] is a `{"$bytes"}` value. */
    fun isBytes(value: JsonElement?): Boolean = base64(value) != null
}
