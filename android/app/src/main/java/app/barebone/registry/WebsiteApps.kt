package app.barebone.registry

import android.content.Context
import android.util.Log
import app.barebone.data.AppRepository
import app.barebone.workspace.InstallLink
import app.barebone.workspace.PublicAddress
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Any https website as an app: fetch the page, follow `<link rel=manifest>`, read the W3C manifest (or fall back
 * to the page title and icons), and store a row keyed by origin and scope. The site is loaded from its real origin
 * in its own WebView profile; nothing is copied to the phone except the icon.
 */
object WebsiteApps {
    const val TIER = "website"
    private const val TAG = "WebsiteApps"
    private const val MAX_PAGE = 2L * 1024 * 1024
    private const val MAX_MANIFEST = 512L * 1024
    private const val MAX_ICON = 1L * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    /** A launch refetches the manifest at most this often. */
    const val REFRESH_MS = 10L * 60 * 1000

    /** What the install sheet shows. [unknownCaps] are ids this build lacks; such a site is refused. */
    class Offer(
        val app: WebManifest.App,
        val icon: ByteArray?,
        val iconUrl: String?,
        val unknownCaps: List<String>,
    ) {
        /** Declared capabilities without a proper reason ([WebManifest.Barebone.badReasons]); such a site is refused. */
        val badReasons: List<String> get() = app.barebone?.badReasons.orEmpty()
    }

    class Fetched(val url: String, val bytes: ByteArray, val contentType: String?)

    /** Phase 1 of the install, off the main thread: page, manifest, icon. */
    fun inspect(address: String, allowLocalHttp: Boolean = false): Offer {
        val page = fetch(address, MAX_PAGE, "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5", allowLocalHttp)
        val html = String(page.bytes, Charsets.UTF_8)
        val scanned = WebManifest.scanPage(html, page.url)
        val app = scanned.manifestUrl?.let { url ->
            runCatching {
                val m = fetch(url, MAX_MANIFEST, "application/manifest+json,application/json;q=0.9,*/*;q=0.5", allowLocalHttp)
                WebManifest.parse(String(m.bytes, Charsets.UTF_8), m.url, page.url)
            }.onFailure { Log.w(TAG, "manifest not used: ${it.message}") }.getOrNull()
        }?.let { parsed ->
            // A manifest with no usable icon still gets the page's icons, else the site's /favicon.ico (as a site
            // without a manifest does), so an icon-less manifest is not left with a letter placeholder.
            if (WebManifest.bestIcon(parsed.icons) != null) parsed
            else parsed.copy(icons = parsed.icons + scanned.icons.ifEmpty { listOf(WebManifest.Icon("${parsed.origin}/favicon.ico")) })
        }?.let { parsed -> if (parsed.themeColor == null) parsed.copy(themeColor = scanned.themeColor) else parsed }
            ?: WebManifest.fallback(scanned)
        val (icon, iconUrl) = fetchIcon(app, allowLocalHttp)
        val unknown = ManifestDiff.declared(app.barebone).second
        return Offer(app, icon, iconUrl, unknown)
    }

    /** Phase 2: store the row (grants nothing) and the icon. Returns the app id. */
    suspend fun install(context: Context, repo: AppRepository, offer: Offer): String {
        require(offer.unknownCaps.isEmpty()) { InstallGate.message(offer.app.name, offer.unknownCaps) }
        if (offer.badReasons.isNotEmpty()) throw InstallGate.BadReasonsException(offer.app.name, offer.badReasons)
        val row = repo.installWebsite(offer.app, offer.iconUrl)
        offer.icon?.let { saveIcon(context, row.id, it) }
        return row.id
    }

    /**
     * A launch's refetch: the manifest straight from its known URL (the page only when the site had none), and the
     * icon only when its address changed.
     */
    private fun reinspect(manifestUrl: String, startUrl: String, iconUrl: String?, allowLocalHttp: Boolean): Offer {
        if (manifestUrl.isBlank()) return inspect(startUrl, allowLocalHttp)
        val m = fetch(manifestUrl, MAX_MANIFEST, "application/manifest+json,application/json;q=0.9,*/*;q=0.5", allowLocalHttp)
        val app = WebManifest.parse(String(m.bytes, Charsets.UTF_8), m.url, startUrl)
        val best = WebManifest.bestIcon(app.icons)?.src
        val (icon, url) = if (best != null && best != iconUrl) fetchIcon(app, allowLocalHttp) else null to iconUrl
        return Offer(app, icon, url, ManifestDiff.declared(app.barebone).second)
    }

    private fun fetchIcon(app: WebManifest.App, allowLocalHttp: Boolean): Pair<ByteArray?, String?> {
        val candidates = listOfNotNull(WebManifest.bestIcon(app.icons)) + app.icons
        for (icon in candidates.distinct().take(4)) {
            val bytes = runCatching { fetch(icon.src, MAX_ICON, "image/*", allowLocalHttp).bytes }.getOrNull() ?: continue
            // Decoded bounded and re-encoded small here, so neither the install sheet nor the home screen ever
            // decodes the site's own bytes; an SVG or oversized image falls through to the next candidate.
            val png = SiteIcon.normalize(bytes) ?: continue
            return png to icon.src
        }
        return null to null
    }

    fun iconFile(context: Context, appId: String): File =
        File(context.filesDir, "barebone/icons/${appId.replace(Regex("[^A-Za-z0-9_-]"), "_")}.img")

    private fun saveIcon(context: Context, appId: String, bytes: ByteArray) {
        runCatching {
            val f = iconFile(context, appId)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(f)
        }.onFailure { Log.w(TAG, "icon not saved", it) }
    }

    private val peerChecked by lazy { PublicAddress.peerCheckingSocketFactory() }

    /** In-flight refreshes, so two quick launches fetch once. */
    private val refreshing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // DEVICE-UNCHECKED (website-refresh): install a site with a `barebone` member, add a capability to it on the server,
    // reopen the app and check its first use asks; remove one and check the dashboard shows it gone.
    /**
     * On launch, off the main thread: refetch the manifest (at most every [REFRESH_MS]), update name, icon and colours,
     * and diff the `barebone` member: new capabilities get no grant row (their first use asks), removed ones lose
     * their grant. Returns the capability diff when the declared set changed, else null. Never throws.
     */
    suspend fun refresh(context: Context, repo: AppRepository, appId: String, now: Long = System.currentTimeMillis()): ManifestDiff.Caps? {
        val row = repo.websiteRow(appId) ?: return null
        if (row.manifestCheckedAt != null && now - row.manifestCheckedAt < REFRESH_MS) return null
        if (!refreshing.add(appId)) return null
        try {
            val offer = runCatching { reinspect(row.manifestUrl, row.startUrl, row.iconUrl, app.barebone.BuildConfig.DEBUG) }
                .onFailure { Log.i(TAG, "refresh skipped: ${it.message}") }
                .getOrNull()
            if (offer == null) {
                repo.markWebsiteChecked(appId, now)
                return null
            }
            // The site moved to another origin: keep the installed one, it is what the grants were given to.
            if (offer.app.origin != WebScope.origin(row.origin)) {
                Log.w(TAG, "manifest now points at another origin; ignored")
                repo.markWebsiteChecked(appId, now)
                return null
            }
            val oldBarebone = WebManifest.parseBareboneText(row.bareboneJson)
            val diff = ManifestDiff.capabilities(ManifestDiff.ids(oldBarebone), ManifestDiff.ids(offer.app.barebone))
            if (offer.unknownCaps.isNotEmpty()) Log.w(TAG, "ignored capabilities this build lacks: ${offer.unknownCaps}")
            if (offer.badReasons.isNotEmpty()) Log.w(TAG, "ignored capabilities without a 10-140 character reason: ${offer.badReasons}")
            // Uninstalled while the manifest was fetched: nothing is written back, no icon is left behind.
            if (!repo.updateWebsite(appId, offer.app, offer.iconUrl ?: row.iconUrl, now)) return null
            offer.icon?.let {
                saveIcon(context, appId, it)
                if (repo.websiteRow(appId) == null) iconFile(context, appId).delete()
            }
            return diff.takeIf { it.added.isNotEmpty() || it.removed.isNotEmpty() }
        } finally {
            refreshing.remove(appId)
        }
    }

    /**
     * GET with every redirect hop checked by [InstallLink.requireSafeUrl] (https only, no local hosts); the final
     * URL is returned, since a site may move from `example.com` to `www.example.com`. The connection itself is
     * checked too ([PublicAddress.peerCheckingSocketFactory]), so a name that resolves to a public address for the
     * check and to a local one for the connection is refused. It goes direct, never through a configured proxy, so
     * the peer checked is the site's own address. [allowLocalHttp] (debug builds) also lets the emulator host and
     * the dev machine through, over http.
     */
    fun fetch(url: String, maxBytes: Long, accept: String, allowLocalHttp: Boolean = false): Fetched {
        var uri: URI = InstallLink.requireSafeUrl(url, allowLocalHttp)
        var hops = 0
        while (true) {
            PublicAddress.requirePublicAddress(uri.host, allowLocalHttp)
            val conn = uri.toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
            try {
                val devHost = allowLocalHttp && InstallLink.isLocalDevHost(uri.host)
                if (conn is javax.net.ssl.HttpsURLConnection && !devHost) conn.sslSocketFactory = peerChecked
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", accept)
                // Some sites serve a bare page to unknown clients; look like the WebView that will load it.
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36 Barebone")
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location") ?: throw IllegalArgumentException("${uri.host} redirected without a Location")
                    if (hops++ >= MAX_REDIRECTS) throw IllegalArgumentException("too many redirects")
                    uri = InstallLink.requireSafeUrl(uri.resolve(location).toString(), allowLocalHttp)
                    continue
                }
                if (code != 200) throw IllegalArgumentException("${uri.host} returned HTTP $code for ${uri.path.ifEmpty { "/" }}")
                if (conn.contentLengthLong > maxBytes) throw IllegalArgumentException("${uri.path} is too large")
                val bytes = conn.inputStream.use { PublicAddress.readBounded(it, maxBytes) }
                    ?: throw IllegalArgumentException("${uri.path} is too large")
                val final = if (uri.rawPath.isNullOrEmpty()) "$uri/" else uri.toString()
                return Fetched(final, bytes, conn.contentType)
            } finally {
                conn.disconnect()
            }
        }
    }
}
