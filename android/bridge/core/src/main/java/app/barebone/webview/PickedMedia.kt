package app.barebone.webview

import app.barebone.util.toHex
import java.security.SecureRandom

/**
 * Files an app picked with `files.pickMedia`, served back on that app's own origin as
 * `/_barebone/v1/picked/<token>` so a page can put them in an `<img>` (a `content://` URI cannot be loaded by a page).
 *
 * The token is 128 random bits and is only ever handed to the app that made the pick; a lookup needs both the app id
 * and the token, so another app (a different origin and handler) cannot reach it even with a leaked token. Entries
 * live in memory for the process, at most [MAX_PER_APP] per app (oldest dropped), and go when the app's data does or
 * its files.pick grant is revoked.
 *
 * Only media is picked and served. A picked file is user content on the app's own origin, so a page asking for
 * `text/html` or `image/svg+xml` must not get one: [isPickMime] refuses such a request, and [isServableMime] refuses
 * to serve such a file even if the resolver reports it.
 */
object PickedMedia {
    const val PATH_PREFIX = "_barebone/v1/picked/"
    const val MAX_PER_APP = 100
    private const val TOKEN_BYTES = 16
    private val TOKEN = Regex("[0-9a-f]{32}")
    private val WILDCARDS = setOf("image/*", "video/*", "audio/*")
    private val CONCRETE = Regex("(image|video|audio)/[a-z0-9][a-z0-9.+-]*")
    private val REFUSED = setOf("image/svg+xml")

    data class Entry(val uri: String, val mime: String)

    private val random = SecureRandom()
    private val byApp = HashMap<String, LinkedHashMap<String, Entry>>()

    /** The types a pick may be asked for: any image, video or audio type (the wildcard forms too), not SVG. */
    fun isPickMime(mime: String): Boolean {
        val m = mime.trim().lowercase()
        if (m in WILDCARDS) return true
        return CONCRETE.matches(m) && m !in REFUSED
    }

    /** Whether a file picked as [mime] may be served: a concrete image, video or audio type, not SVG. */
    fun isServableMime(mime: String): Boolean {
        val m = mime.substringBefore(';').trim().lowercase()
        return CONCRETE.matches(m) && m !in REFUSED
    }

    /** The app-relative URL for a new pick of [uri]. */
    @Synchronized
    fun register(webAppId: String, uri: String, mime: String): String {
        val token = ByteArray(TOKEN_BYTES).also { random.nextBytes(it) }.toHex()
        val map = byApp.getOrPut(webAppId) { LinkedHashMap() }
        map[token] = Entry(uri, mime)
        while (map.size > MAX_PER_APP) map.remove(map.keys.first())
        return "/$PATH_PREFIX$token"
    }

    /** The pick for [token] if [webAppId] made it; null for a bad token, another app's token or a forgotten one. */
    @Synchronized
    fun lookup(webAppId: String?, token: String): Entry? {
        if (webAppId == null || !TOKEN.matches(token)) return null
        return byApp[webAppId]?.get(token)
    }

    /** Forgets every pick of [webAppId]. Called when its files.pick grant goes and when its data goes. */
    @Synchronized
    fun clear(webAppId: String) {
        byApp.remove(webAppId)
    }

    @Synchronized
    internal fun clearAll() = byApp.clear()
}
