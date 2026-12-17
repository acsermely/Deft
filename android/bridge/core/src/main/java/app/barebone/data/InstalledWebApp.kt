package app.barebone.data

import android.net.Uri
import app.barebone.catalog.Capability

/** One installed web app as the bridge sees it (the launcher builds it from its database row). */
data class InstalledWebApp(
    val id: String,
    val name: String,
    val startUrl: String,
    val origin: String,
    val manifestUrl: String,
    val requiredCapabilities: List<Capability>,
    val filesAllAccess: Boolean,
    val filesTreeUri: String?,
    val confirmBiometric: Boolean,
    val workspaceSlug: String?,
    val tier: String = "local",
    val originId: String? = null,
    /** An installed website's W3C manifest scope; null for local-origin apps. */
    val scope: String? = null,
)

fun originOf(url: String): String {
    val uri = Uri.parse(url)
    val scheme = uri.scheme ?: return ""
    val authority = uri.authority ?: return ""
    return "$scheme://$authority"
}

/** Scheme + host + non-default port, lowercased. Use for lock comparisons. */
fun canonicalOrigin(url: String): String {
    val uri = Uri.parse(url)
    val scheme = uri.scheme?.lowercase() ?: return originOf(url).lowercase()
    val host = uri.host?.lowercase() ?: return originOf(url).lowercase()
    val port = uri.port
    val drop = port <= 0 || (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
    return if (drop) "$scheme://$host" else "$scheme://$host:$port"
}

fun originMatches(promptOrigin: String, installedOrigin: String): Boolean {
    return canonicalOrigin(promptOrigin) == canonicalOrigin(installedOrigin)
}
