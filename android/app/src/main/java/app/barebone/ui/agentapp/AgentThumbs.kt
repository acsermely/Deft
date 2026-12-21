package app.barebone.ui.agentapp

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import app.barebone.agent.AgentAttachment
import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/**
 * An attached image's small JPEG thumbnail, encoded once per image and remembered. The page gets only a URL
 * (`/thumb/<token>`, served by [AgentPathHandler] from here), never the pixels in the event stream.
 *
 * The token is a per-process random nonce plus the attachment id: unguessable, and it dies with the process (ids restart
 * from the same numbers, so a stale URL can never show another image). [bytes] answers only for tokens that name an
 * entry of the cache.
 */
object AgentThumbs {
    private const val QUALITY = 72
    private const val KEEP = 256
    private val nonce = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val cache = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean = size > KEEP
    }

    /** The page-relative URL of [image]'s thumbnail, or null when it cannot be encoded. Encodes on first use. */
    fun url(image: AgentAttachment.Image): String? {
        synchronized(cache) { if (cache.containsKey(image.id)) return PATH + token(image.id) }
        val jpeg = runCatching {
            val out = ByteArrayOutputStream()
            if (!image.thumb.asAndroidBitmap().compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) return null
            out.toByteArray()
        }.getOrNull() ?: return null
        synchronized(cache) { cache[image.id] = jpeg }
        return PATH + token(image.id)
    }

    /** The JPEG for a token handed out by [url]; null for anything else. */
    fun bytes(token: String): ByteArray? {
        val m = TOKEN.matchEntire(token) ?: return null
        if (m.groupValues[1] != nonce) return null
        val id = m.groupValues[2].toLongOrNull() ?: return null
        return synchronized(cache) { cache[id] }
    }

    private fun token(id: Long) = "$nonce-$id"

    const val PATH = "/thumb/"
    private val TOKEN = Regex("([0-9a-f]{16})-([0-9]{1,18})")
}
