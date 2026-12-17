package app.barebone.registry

import java.net.URI

/**
 * Origins and W3C manifest scopes for installed websites. java.net.URI only (no android.net.Uri), so the
 * rules run in plain unit tests.
 */
object WebScope {
    /** `scheme://host[:port]`, lowercased, default port dropped; null when [url] is not an http(s) URL with a host. */
    fun origin(url: String): String? {
        val uri = parse(url) ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val port = uri.port
        val drop = port <= 0 || (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return if (drop) "$scheme://$host" else "$scheme://$host:$port"
    }

    /** The URL's path, `/` when empty; query and fragment are not part of it. */
    fun path(url: String): String? {
        val uri = parse(url) ?: return null
        return uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
    }

    /**
     * W3C "within scope": same origin, and the scope's path is a prefix of the URL's path. Query and
     * fragment of either are ignored.
     */
    fun inScope(url: String, scope: String): Boolean {
        val o = origin(url) ?: return false
        if (o != origin(scope)) return false
        val p = path(url) ?: return false
        val s = path(scope) ?: return false
        return p.startsWith(s)
    }

    /** The default scope for a start URL: its path up to and including the last `/`. */
    fun defaultScope(startUrl: String): String? {
        val o = origin(startUrl) ?: return null
        val p = path(startUrl) ?: return null
        return o + p.substring(0, p.lastIndexOf('/') + 1)
    }

    /** [ref] resolved against [base]; null when either does not parse. */
    fun resolve(base: String, ref: String): String? = runCatching {
        val b = URI(base.trim())
        val r = ref.trim()
        if (r.isEmpty()) return@runCatching null
        // URI.resolve keeps an empty path for "https://host" + "x"; give the base a root first.
        val fixed = if (b.rawPath.isNullOrEmpty() && b.host != null) URI("${b.scheme}://${b.rawAuthority}/") else b
        fixed.resolve(URI(encodeSpaces(r))).toString()
    }.getOrNull()

    private fun parse(url: String): URI? = runCatching { URI(encodeSpaces(url.trim())) }.getOrNull()

    private fun encodeSpaces(s: String): String = s.replace(" ", "%20")
}
