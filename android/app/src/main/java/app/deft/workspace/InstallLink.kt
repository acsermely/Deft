package app.deft.workspace

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

object InstallLink {
    const val MAX_URL = 2048

    private val LOCAL_DEV_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    /**
     * The site's base URL from `https://deft.fyi/i#src=<url-encoded url>` (src in the fragment) or
     * `deft://install?src=<url-encoded url>` (src in the query), normalized by [siteBase]. Throws
     * IllegalArgumentException with a short human message otherwise.
     */
    fun parse(link: String, allowLocalHttp: Boolean = false): String {
        require(link.length <= MAX_URL) { "install link is too long" }
        val uri = try {
            URI(link)
        } catch (e: URISyntaxException) {
            throw IllegalArgumentException("not a valid install link")
        }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        val src = when {
            scheme == "https" && host == "deft.fyi" && (uri.path == "/i" || uri.path == "/i/") ->
                param(uri.rawFragment, "src")
            scheme == "deft" && host == "install" -> param(uri.rawQuery, "src")
            else -> throw IllegalArgumentException("not a Deft install link")
        }
        return siteBase(requireSafeUrl(src, allowLocalHttp)).toString()
    }

    /**
     * The folder a site's files sit in: query and fragment dropped, and a last path segment that
     * names a file (`index.html`, `deft-package.json`) dropped too, so a link to any page of the
     * site works. `.` and `..` segments are resolved (`/a/../b/` is `/b/`), and a `..` that would climb
     * above the host's root is refused. Always ends with `/`.
     */
    fun siteBase(uri: URI): URI {
        val path = uri.normalize().rawPath.orEmpty()
        require(path.split('/').none { it == ".." }) { "site address must not climb above the site root" }
        val last = path.substringAfterLast('/')
        val dir = when {
            path.endsWith("/") -> path
            '.' in last -> path.substringBeforeLast('/') + "/"
            else -> "$path/"
        }
        return URI("${uri.scheme}://${uri.rawAuthority}${if (dir.startsWith("/")) dir else "/$dir"}")
    }

    /** Checks a package URL; also used for every redirect hop. Returns the URI. */
    fun requireSafeUrl(url: String, allowLocalHttp: Boolean = false): URI {
        require(url.length <= MAX_URL) { "package URL is too long" }
        val uri = try {
            URI(url)
        } catch (e: URISyntaxException) {
            throw IllegalArgumentException("package URL is not valid")
        }
        val scheme = uri.scheme?.lowercase() ?: throw IllegalArgumentException("package URL needs a scheme")
        val host = uri.host?.lowercase() ?: throw IllegalArgumentException("package URL needs a host")
        require(uri.rawUserInfo == null) { "package URL must not contain a username or password" }
        // Debug builds can serve packages from the emulator host and the dev machine; release builds never can.
        if (allowLocalHttp && host in LOCAL_DEV_HOSTS) {
            require(scheme == "http" || scheme == "https") { "package URL must use http or https" }
            return uri
        }
        require(scheme == "https") { "package URL must use https" }
        // A web page must not make Deft fetch from the LAN or the device itself.
        require(!host.contains(':') && !host.startsWith("[")) { "package URL must not be an IPv6 address" }
        require(!IPV4.matches(host)) { "package URL must not be an IP address" }
        require(host != "localhost" && !host.endsWith(".localhost") && !host.endsWith(".local")) {
            "package URL must not point at a local host"
        }
        return uri
    }

    /**
     * The address an install link carries, as given (not cut to its folder): the `src` of a `deft.fyi/i`,
     * `deft://install` or `web+deft:install` link, or the link itself when it is a plain https address.
     * Checked with [requireSafeUrl].
     */
    fun source(link: String, allowLocalHttp: Boolean = false): String {
        require(link.length <= MAX_URL) { "install link is too long" }
        val trimmed = link.trim()
        if (trimmed.startsWith("web+deft:", ignoreCase = true)) {
            val rest = trimmed.substringAfter(':').removePrefix("//")
            require(rest.startsWith("install", ignoreCase = true)) { "not a Deft install link" }
            return requireSafeUrl(param(rest.substringAfter('?', ""), "src"), allowLocalHttp).toString()
        }
        val uri = try {
            URI(trimmed)
        } catch (e: URISyntaxException) {
            throw IllegalArgumentException("not a valid install link")
        }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        val src = when {
            scheme == "https" && host == "deft.fyi" && (uri.path == "/i" || uri.path == "/i/") -> param(uri.rawFragment, "src")
            scheme == "deft" && host == "install" -> param(uri.rawQuery, "src")
            scheme == "https" || scheme == "http" -> trimmed
            else -> throw IllegalArgumentException("not a Deft install link")
        }
        return requireSafeUrl(src, allowLocalHttp).toString()
    }

    /** What a person types in the "Add website" field: `example.com/app` becomes `https://example.com/app`. */
    fun websiteInput(input: String): String {
        val t = input.trim()
        require(t.isNotEmpty()) { "type a web address" }
        val withScheme = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(t)) t else "https://$t"
        val uri = requireSafeUrl(withScheme)
        return if (uri.rawPath.isNullOrEmpty()) "$withScheme/" else withScheme
    }

    private fun param(raw: String?, name: String): String {
        val value = raw?.split('&')
            ?.firstOrNull { it.substringBefore('=') == name }
            ?.substringAfter('=', "")
            ?: ""
        require(value.isNotEmpty()) { "install link has no src" }
        return URLDecoder.decode(value, "UTF-8")
    }
}
