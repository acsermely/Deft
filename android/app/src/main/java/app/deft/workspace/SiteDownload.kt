package app.deft.workspace

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Downloads an app from a site in two steps. [inspect] fetches `deft-package.json`, `manifest.json` and
 * the icon: enough for the install sheet, small and bounded by the listed sizes. After the user agrees,
 * [stage] streams every file to a folder on disk, checking each against its listed size and hash while
 * it is written. All files come from the site's own origin.
 */
object SiteDownload {
    private const val MAX_REDIRECTS = 3

    /** HTTP 404: the site has no such file (for the install sheet: no `deft-package.json`, so it is a plain website). */
    class MissingFile(message: String) : IllegalArgumentException(message)
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    /**
     * An icon bigger than this is not shown on the sheet (it is still installed with the app).
     * Fixed at 2 MiB, not the binary-file default: the icon is fetched before the user agrees to
     * the install, so the pre-consent download has to stay small whatever the user sets in limits.toml.
     */
    private const val MAX_ICON_BYTES = 2L * 1024 * 1024

    /**
     * [site] is [normalizedBase] of the site: the folder the app's files sit in, always ending in `/`.
     * An unsigned app is pinned to it, so only the same site can update it.
     */
    class Site(val base: URI, val site: String, val verified: DeftPackage.Verified)

    /**
     * Phase 1: the listing, the manifest and the icon, each checked against the listing. The caps are
     * the `storage.large` ones when the manifest declares it (the sheet shows the size, so the user
     * sees what a big app costs), else the normal ones; the listed sizes must fit them and fit
     * [usableBytes] of free space, or this throws before anything large is downloaded.
     * [existingBytes] gets the app id and returns what an update of that app already occupies on
     * disk (project plus rollback backup), which the install needs room for as well.
     * The manifest is parsed with the launcher's own parser, so a manifest it would refuse fails here.
     */
    // DEVICE-UNCHECKED (install): install a site from a deft.fyi/i link on a phone, then an update from the same site, and check an unsigned update to a signed app is refused
    fun inspect(
        base: String,
        allowLocalHttp: Boolean = false,
        usableBytes: Long = Long.MAX_VALUE,
        existingBytes: (appId: String) -> Long = { 0L },
    ): Site {
        // siteBase makes the folder end in '/', so a base typed without it can't resolve files from its parent.
        val baseUri = InstallLink.siteBase(InstallLink.requireSafeUrl(base, allowLocalHttp))
        val site = normalizedBase(baseUri)
        val listing = DeftPackage.parseListing(
            fetch(fileUrl(baseUri, DeftPackage.PACKAGE_FILE), DeftPackage.MAX_LISTING_BYTES, allowLocalHttp, site, DeftPackage.PACKAGE_FILE),
        )
        fun small(path: String, entry: DeftPackage.Entry): ByteArray =
            open(fileUrl(baseUri, path), entry.size, allowLocalHttp, site) { DeftPackage.readVerified(it, entry, path) }

        val manifestEntry = listing.files.getValue("manifest.json")
        DeftPaths.requireContentSize(DeftPaths.parse("manifest.json"), manifestEntry.size)
        val manifest = small("manifest.json", manifestEntry)
        val parsed = DeftPackage.parseManifest(manifest)
        val caps = if (DeftPackage.declaresLarge(parsed)) DeftPaths.largeCaps(usableBytes) else DeftPaths.normalCaps()
        DeftPackage.requireFits(listing, caps, usableBytes, existingBytes(parsed.id))
        val iconPath = DeftPackage.manifestString(manifest, "icon")?.trimStart('/')
        val iconEntry = iconPath?.let { listing.files[it] }?.takeIf { it.size <= MAX_ICON_BYTES }
        val icon = if (iconPath != null && iconEntry != null) small(iconPath, iconEntry) else null
        return Site(baseUri, site, DeftPackage.verified(listing, manifest, icon, caps))
    }

    /**
     * Phase 2: writes every file of [site] into [staging] (made if needed). The manifest and icon
     * from [inspect] are written as they are; the rest is streamed from the site straight to disk,
     * never held whole in memory. [onProgress] gets the bytes written so far. Throws, leaving
     * [staging] for the caller to delete, on a wrong size or hash or a folder that doesn't match the listing.
     */
    fun stage(site: Site, staging: File, allowLocalHttp: Boolean = false, onProgress: (Long) -> Unit = {}) {
        val v = site.verified
        val within = site.site
        staging.mkdirs()
        var done = 0L
        val have = HashSet<String>()
        fun put(path: String, bytes: ByteArray) {
            DeftPackage.stageFile(staging, path).writeBytes(bytes)
            have += path
            done += bytes.size
        }
        put("manifest.json", v.manifest)
        val iconPath = DeftPackage.manifestString(v.manifest, "icon")?.trimStart('/')
        if (v.icon != null && iconPath != null) put(iconPath, v.icon)
        onProgress(done)
        for ((path, entry) in v.entries) {
            if (path in have) continue
            val out = DeftPackage.stageFile(staging, path)
            open(fileUrl(site.base, path), entry.size, allowLocalHttp, within) { input ->
                out.outputStream().use { sink ->
                    DeftPackage.copyVerified(input, entry, path, sink) { n ->
                        done += n
                        onProgress(done)
                    }
                }
            }
        }
        DeftPackage.requireStaged(v.entries, staging)
    }

    /**
     * The site's address with the scheme and host lowercased, a default port dropped, and the query
     * and fragment left out, so `https://X:443/a` and `https://x/a/` name the same site. The pin and
     * the update check compare these strings.
     */
    fun normalizedBase(uri: URI): String {
        // siteBase resolves `.` and `..` segments, so `/a/../b/` and `/b/` are one site.
        val base = InstallLink.siteBase(uri)
        return originOf(base) + base.rawPath
    }

    /** `scheme://host[:port]`, lowercased, with the port left out when it is the scheme's default. */
    fun originOf(uri: URI): String {
        val scheme = uri.scheme.lowercase()
        val host = uri.host.lowercase()
        val defaultPort = when (scheme) {
            "https" -> 443
            "http" -> 80
            else -> -1
        }
        val port = if (uri.port == -1 || uri.port == defaultPort) "" else ":${uri.port}"
        return "$scheme://$host$port"
    }

    /** [path] passed [DeftPaths.parse] ([a-z0-9._-] segments), so it resolves under [base] without encoding. */
    private fun fileUrl(base: URI, path: String): String {
        val url = base.resolve(path)
        if (originOf(url) != originOf(base)) throw IllegalArgumentException("$path is not on ${base.host}")
        return url.toString()
    }

    /**
     * Downloads [url] and returns its body, following redirects by hand. With [withinSite] set (a
     * [normalizedBase] string), every redirect target must be on that origin and under that folder,
     * or the fetch is refused. [what] names the download in the "too large" message.
     */
    fun fetch(url: String, maxBytes: Long, allowLocalHttp: Boolean = false, withinSite: String? = null, what: String = "download"): ByteArray =
        open(url, maxBytes, allowLocalHttp, withinSite) { readBounded(it, maxBytes) }
            ?: throw IllegalArgumentException("$what is larger than ${DeftPackage.formatSize(maxBytes)}")

    /**
     * Opens [url] (redirects as in [fetch]) and runs [use] on the body stream; the connection closes
     * afterwards. A response that announces more than [maxBytes] is refused before reading it.
     */
    fun <T> open(url: String, maxBytes: Long, allowLocalHttp: Boolean = false, withinSite: String? = null, use: (InputStream) -> T): T {
        var uri = InstallLink.requireSafeUrl(url, allowLocalHttp)
        var redirects = 0
        while (true) {
            // Redirects are followed by hand so every hop goes through InstallLink.requireSafeUrl.
            requirePublicAddress(uri.host, allowLocalHttp)
            val conn = uri.toURL().openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.useCaches = false
                conn.requestMethod = "GET"
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IllegalArgumentException("${uri.host} redirected without a Location")
                    if (redirects++ >= MAX_REDIRECTS) throw IllegalArgumentException("too many redirects")
                    val next = InstallLink.requireSafeUrl(uri.resolve(location).toString(), allowLocalHttp)
                    // An app's files come from its site folder only: the pin includes the path, so a redirect
                    // to a sibling folder on the same host would hand the files to a different site.
                    if (withinSite != null && !isWithinSite(next, withinSite)) {
                        throw IllegalArgumentException("${uri.host} redirected to another site")
                    }
                    uri = next
                    continue
                }
                if (code == 404) throw MissingFile("${uri.path} is missing on ${uri.host}")
                if (code != 200) throw IllegalArgumentException("${uri.host} returned HTTP $code for ${uri.path}")
                if (conn.contentLengthLong > maxBytes) throw IllegalArgumentException("${uri.path} is larger than listed")
                return conn.inputStream.use(use)
            } finally {
                conn.disconnect()
            }
        }
    }

    /** [uri] is on [site]'s origin and under its folder ([site] is a [normalizedBase], so it ends in `/`). */
    fun isWithinSite(uri: URI, site: String): Boolean {
        val clean = uri.normalize()
        return (originOf(clean) + clean.rawPath.orEmpty()).startsWith(site)
    }

    /** Reads [input] to the end, or returns null as soon as it passes [limit] bytes. */
    fun readBounded(input: InputStream, limit: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray()
            total += n
            if (total > limit) return null
            out.write(buf, 0, n)
        }
    }

    /**
     * A public name can still resolve to the LAN or the phone itself (`127.0.0.1.nip.io`), so the
     * resolved addresses are checked too. The connection resolves again, so a fast DNS rebind
     * could slip past; this only keeps an install link from pointing at local services casually.
     */
    internal fun requirePublicAddress(host: String, allowLocalHttp: Boolean) {
        if (allowLocalHttp && host.lowercase() in setOf("localhost", "127.0.0.1", "10.0.2.2")) return
        val addresses = try {
            InetAddress.getAllByName(host)
        } catch (e: java.net.UnknownHostException) {
            throw IllegalArgumentException("can't find $host")
        }
        for (a in addresses) {
            if (isLocalAddress(a)) throw IllegalArgumentException("$host points at a local address")
        }
    }

    /**
     * Loopback, LAN, link-local, unspecified, multicast, IPv6 unique-local, carrier-grade NAT
     * (100.64.0.0/10), benchmarking (198.18.0.0/15), "this network" (0.0.0.0/8) and reserved
     * (240.0.0.0/4) addresses. An IPv6 address that wraps an IPv4 one (`::ffff:a.b.c.d` mapped,
     * `::a.b.c.d` compatible, `64:ff9b::a.b.c.d` NAT64, `2002:aabb:ccdd::` 6to4) is judged by the
     * IPv4 address inside.
     */
    fun isLocalAddress(a: InetAddress): Boolean {
        val raw = a.address
        if (a is Inet6Address && raw.size == 16) {
            fun b(i: Int) = raw[i].toInt() and 0xff
            val prefixZero = (0 until 10).all { b(it) == 0 }
            val mapped = prefixZero && b(10) == 0xff && b(11) == 0xff
            val compatible = prefixZero && b(10) == 0 && b(11) == 0
            val nat64 = b(0) == 0x00 && b(1) == 0x64 && b(2) == 0xff && b(3) == 0x9b && (4 until 12).all { b(it) == 0 }
            val sixToFour = b(0) == 0x20 && b(1) == 0x02
            val inner = when {
                mapped || compatible || nat64 -> raw.copyOfRange(12, 16)
                sixToFour -> raw.copyOfRange(2, 6)
                else -> null
            }
            if (inner != null) return isLocalAddress(InetAddress.getByAddress(inner))
        }
        val uniqueLocal = a is Inet6Address && (raw[0].toInt() and 0xfe) == 0xfc
        val v4 = raw.size == 4
        val first = raw[0].toInt() and 0xff
        val carrierGradeNat = v4 && first == 100 && (raw[1].toInt() and 0xc0) == 0x40
        val benchmarking = v4 && first == 198 && (raw[1].toInt() and 0xfe) == 18
        val thisNetwork = v4 && first == 0
        val reserved = v4 && first >= 240
        return a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
            a.isAnyLocalAddress || a.isMulticastAddress || uniqueLocal || carrierGradeNat ||
            benchmarking || thisNetwork || reserved
    }
}
