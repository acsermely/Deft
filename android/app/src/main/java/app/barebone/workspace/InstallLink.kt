package app.barebone.workspace

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

object InstallLink {
    const val MAX_URL = 2048

    private val LOCAL_DEV_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    /** The emulator host or the dev machine, which a debug build may install from ([requireSafeUrl] allowLocalHttp). */
    fun isLocalDevHost(host: String?): Boolean = host?.lowercase() in LOCAL_DEV_HOSTS

    /** Checks an address to install from; also used for every redirect hop. Returns the URI. */
    fun requireSafeUrl(url: String, allowLocalHttp: Boolean = false): URI {
        require(url.length <= MAX_URL) { "address is too long" }
        val uri = try {
            URI(url)
        } catch (e: URISyntaxException) {
            throw IllegalArgumentException("address is not valid")
        }
        val scheme = uri.scheme?.lowercase() ?: throw IllegalArgumentException("address needs a scheme")
        val host = uri.host?.lowercase() ?: throw IllegalArgumentException("address needs a host")
        require(uri.rawUserInfo == null) { "address must not contain a username or password" }
        // Debug builds can install sites from the emulator host and the dev machine; release builds never can.
        if (allowLocalHttp && host in LOCAL_DEV_HOSTS) {
            require(scheme == "http" || scheme == "https") { "address must use http or https" }
            return uri
        }
        require(scheme == "https") { "address must use https" }
        // A web page must not make Barebone fetch from the LAN or the device itself.
        require(!host.contains(':') && !host.startsWith("[")) { "address must not be an IPv6 address" }
        require(!IPV4.matches(host)) { "address must not be an IP address" }
        require(host != "localhost" && !host.endsWith(".localhost") && !host.endsWith(".local")) {
            "address must not point at a local host"
        }
        return uri
    }

    /**
     * The address an install link carries, as given (not cut to its folder): the `src` of a `barebone.dev/i`,
     * `barebone://install` or `web+barebone:install` link, or the link itself when it is a plain https address.
     * Checked with [requireSafeUrl].
     */
    fun source(link: String, allowLocalHttp: Boolean = false): String {
        require(link.length <= MAX_URL) { "install link is too long" }
        val trimmed = link.trim()
        if (trimmed.startsWith("web+barebone:", ignoreCase = true)) {
            val rest = trimmed.substringAfter(':').removePrefix("//")
            require(rest.startsWith("install", ignoreCase = true)) { "not a Barebone install link" }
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
            scheme == "https" && host == "barebone.dev" && (uri.path == "/i" || uri.path == "/i/") -> param(uri.rawFragment, "src")
            scheme == "barebone" && host == "install" -> param(uri.rawQuery, "src")
            scheme == "https" || scheme == "http" -> trimmed
            else -> throw IllegalArgumentException("not a Barebone install link")
        }
        return requireSafeUrl(src, allowLocalHttp).toString()
    }

    /**
     * True for an explicit install link that arrives as an ordinary web link (`https://barebone.dev/i#src=...`).
     * InstallActivity has no https filter of its own (a second one made Android list Barebone twice), so such a
     * link reaches Barebone through the browser entry, and link routing hands it to the install sheet first. Plain
     * https addresses are not install links here: they are pages to open.
     */
    fun isInstallLink(link: String): Boolean {
        if (link.length > MAX_URL) return false
        val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && uri.host.equals("barebone.dev", ignoreCase = true) &&
            (uri.path == "/i" || uri.path == "/i/")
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
