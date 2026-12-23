package app.barebone.registry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * What an installed website is made of: the W3C web app manifest (`name`, `short_name`, `icons`, `start_url`,
 * `scope`, `theme_color`, `background_color`, `display`) plus Barebone's own `barebone` member, or, for a site with no
 * manifest, the page's title and icons with the origin as scope. Pure; no network and no Android types.
 */
object WebManifest {
    data class Icon(val src: String, val sizes: String? = null, val type: String? = null, val purpose: String? = null)

    /** One declared capability of the `barebone` member, as written (the catalog check happens at install). */
    data class DeclaredCap(val id: String, val reason: String)

    /**
     * The `barebone` member. [raw] is kept as written so the next launch can diff against it. [triggers] and [handles]
     * are read through [WebsiteBarebone]. [capabilities] holds only entries with a reason of [REASON_LENGTH]
     * characters; [badReasons] are the ids whose reason is missing or out of range (the install sheet refuses such a
     * site, a refresh leaves them undeclared).
     */
    data class Barebone(
        val capabilities: List<DeclaredCap>,
        val triggers: JsonArray?,
        val handles: JsonObject?,
        val raw: JsonObject,
        val badReasons: List<String> = emptyList(),
    )

    /** The length a capability reason must have; the same rule as local manifests, check.ts and barebone-lint FL708. */
    val REASON_LENGTH = 10..140

    data class App(
        val name: String,
        val shortName: String?,
        val startUrl: String,
        val scope: String,
        val origin: String,
        /** Null when the site has no manifest (the fallback from the page). */
        val manifestUrl: String?,
        val icons: List<Icon>,
        val themeColor: String?,
        val backgroundColor: String?,
        val display: String,
        val barebone: Barebone?,
    )

    /** What the HTML page says about itself. URLs are already resolved against the page (and its `<base>`). */
    data class Page(
        val url: String,
        val title: String?,
        val manifestUrl: String?,
        val icons: List<Icon>,
        val themeColor: String?,
    )

    private val DISPLAYS = setOf("fullscreen", "standalone", "minimal-ui", "browser")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * W3C manifest processing, simplified: `start_url` must be on the document's origin (else the document URL),
     * `scope` must contain `start_url` and share its origin (else the start URL's folder). Throws
     * IllegalArgumentException when [text] is not a JSON object.
     */
    fun parse(text: String, manifestUrl: String, documentUrl: String): App {
        val root = runCatching { json.parseToJsonElement(text.removePrefix("\uFEFF")) as? JsonObject }.getOrNull()
            ?: throw IllegalArgumentException("the site's manifest is not valid JSON")
        val docOrigin = WebScope.origin(documentUrl) ?: throw IllegalArgumentException("not a web address: $documentUrl")
        val start = root.str("start_url")?.let { WebScope.resolve(manifestUrl, it) }
            ?.takeIf { WebScope.origin(it) == docOrigin }
            ?: documentUrl
        val scope = root.str("scope")?.let { WebScope.resolve(manifestUrl, it) }
            ?.takeIf { WebScope.origin(it) == docOrigin && WebScope.inScope(start, it) }
            ?: WebScope.defaultScope(start)
            ?: "$docOrigin/"
        val name = root.str("name")?.let(::cleanName)
        val short = root.str("short_name")?.let(::cleanName)
        val icons = (root["icons"] as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val src = o.str("src")?.let { WebScope.resolve(manifestUrl, it) } ?: return@mapNotNull null
            if (!src.startsWith("https://") && !src.startsWith("http://")) return@mapNotNull null
            Icon(src, o.str("sizes"), o.str("type"), o.str("purpose"))
        }
        val display = root.str("display")?.trim()?.lowercase()?.takeIf { it in DISPLAYS } ?: "browser"
        return App(
            name = name ?: short ?: hostOf(docOrigin),
            shortName = short,
            startUrl = start,
            scope = scope,
            origin = docOrigin,
            manifestUrl = manifestUrl,
            icons = icons,
            themeColor = root.str("theme_color")?.trim()?.takeIf { it.isNotEmpty() },
            backgroundColor = root.str("background_color")?.trim()?.takeIf { it.isNotEmpty() },
            display = display,
            barebone = (root["barebone"] as? JsonObject)?.let { parseBarebone(it) },
        )
    }

    /** A site with no manifest: the page title (else the host), its icons (else /favicon.ico), scope = the origin. */
    /**
     * A site's name as the consent and confirm screens show it: one line, at most 80 characters, and without the
     * invisible characters that turn text around, so a name cannot look like another one. Null when nothing is left.
     */
    fun cleanName(raw: String): String? =
        raw.take(400).map { if (it.isWhitespace() || it.isISOControl() || it in TURNS_TEXT) ' ' else it }.joinToString("")
            .replace(Regex(" +"), " ").trim().take(80).trim().takeIf { it.isNotEmpty() }

    private const val TURNS_TEXT = "\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069\u200E\u200F\u061C"

    fun fallback(page: Page): App {
        val origin = WebScope.origin(page.url) ?: throw IllegalArgumentException("not a web address: ${page.url}")
        val icons = page.icons.ifEmpty { listOf(Icon("$origin/favicon.ico")) }
        return App(
            name = page.title?.let(::cleanName) ?: hostOf(origin),
            shortName = null,
            startUrl = page.url,
            scope = "$origin/",
            origin = origin,
            manifestUrl = null,
            icons = icons,
            themeColor = page.themeColor,
            backgroundColor = null,
            display = "browser",
            barebone = null,
        )
    }

    /**
     * The `barebone` member. A capability entry without a string `id` is skipped; one whose reason is missing or not
     * [REASON_LENGTH] characters (a bare id string has none) goes to [Barebone.badReasons], not [Barebone.capabilities].
     */
    fun parseBarebone(o: JsonObject): Barebone {
        val all = (o["capabilities"] as? JsonArray).orEmpty().mapNotNull { el ->
            when (el) {
                is JsonObject -> el.str("id")?.trim()?.takeIf { it.isNotEmpty() }?.let { DeclaredCap(it, el.str("reason").orEmpty()) }
                is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { el.isString && it.isNotEmpty() }?.let { DeclaredCap(it, "") }
                else -> null
            }
        }.distinctBy { it.id }
        val (caps, bad) = all.partition { it.reason.length in REASON_LENGTH }
        return Barebone(
            capabilities = caps,
            triggers = o["triggers"] as? JsonArray,
            handles = o["handles"] as? JsonObject,
            raw = o,
            badReasons = bad.map { it.id },
        )
    }

    /** The stored `barebone` member text, or null for none / not an object. */
    fun parseBareboneText(text: String?): Barebone? {
        if (text.isNullOrBlank()) return null
        val o = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        return parseBarebone(o)
    }

    /**
     * The icon to show: not SVG (Android cannot decode it), `purpose` "any" or unset before "maskable", then the size
     * closest to 192 px, larger preferred. Null when none fits.
     */
    fun bestIcon(icons: List<Icon>): Icon? {
        val usable = icons.filter { icon ->
            val t = icon.type?.lowercase().orEmpty()
            !t.contains("svg") && !icon.src.substringBefore('?').lowercase().endsWith(".svg")
        }
        if (usable.isEmpty()) return null
        return usable.sortedWith(
            compareBy<Icon> { if (purposeAny(it)) 0 else 1 }
                .thenBy { sizeScore(largestSize(it)) },
        ).first()
    }

    private fun purposeAny(icon: Icon): Boolean {
        val p = icon.purpose?.lowercase()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty()
        return p.isEmpty() || "any" in p
    }

    /** The largest square edge in `sizes` ("48x48 192x192"); 0 when unknown. */
    fun largestSize(icon: Icon): Int =
        icon.sizes.orEmpty().lowercase().split(Regex("\\s+")).mapNotNull { s ->
            s.substringBefore('x').toIntOrNull()
        }.maxOrNull() ?: 0

    private fun sizeScore(size: Int): Int = when {
        size == 0 -> 10_000
        size >= 192 -> size - 192
        else -> 1_000 + (192 - size)
    }

    // ---- HTML ----

    private val LINK = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val META = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val BASE = Regex("<base\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val TITLE = Regex("<title\\b[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
    private val ATTR = Regex("([A-Za-z_:][-A-Za-z0-9_:.]*)\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))")

    /**
     * Reads `<link rel=manifest>`, the icons (`icon`, `shortcut icon`, `apple-touch-icon`), `<title>`,
     * `<meta name=theme-color>` and `<base href>` from [html], fetched from [pageUrl] (the URL after redirects).
     * Regex based: enough for the head of a real page, not a full HTML parser.
     */
    fun scanPage(html: String, pageUrl: String): Page {
        val head = html.take(512 * 1024)
        val base = BASE.findAll(head).firstNotNullOfOrNull { attrs(it.value)["href"] }
            ?.let { WebScope.resolve(pageUrl, it) } ?: pageUrl
        var manifest: String? = null
        val icons = mutableListOf<Icon>()
        for (m in LINK.findAll(head)) {
            val a = attrs(m.value)
            val rel = a["rel"]?.lowercase()?.split(Regex("\\s+"))?.toSet() ?: continue
            val href = a["href"]?.let { WebScope.resolve(base, it) } ?: continue
            if (!href.startsWith("https://") && !href.startsWith("http://")) continue
            when {
                "manifest" in rel -> if (manifest == null) manifest = href
                "apple-touch-icon" in rel || "apple-touch-icon-precomposed" in rel ->
                    icons += Icon(href, a["sizes"] ?: "180x180", a["type"], null)
                "icon" in rel -> icons += Icon(href, a["sizes"], a["type"], null)
            }
        }
        val title = TITLE.find(head)?.groupValues?.get(1)?.let { decode(it).replace(Regex("\\s+"), " ").trim() }
            ?.takeIf { it.isNotEmpty() }
        val theme = META.findAll(head).map { attrs(it.value) }
            .firstOrNull { it["name"]?.lowercase() == "theme-color" && it["media"] == null }
            ?.get("content")?.trim()?.takeIf { it.isNotEmpty() }
        return Page(pageUrl, title, manifest, icons, theme)
    }

    private fun attrs(tag: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (m in ATTR.findAll(tag)) {
            val key = m.groupValues[1].lowercase()
            if (key in out) continue
            val v = m.groups[3]?.value ?: m.groups[4]?.value ?: m.groups[5]?.value ?: ""
            out[key] = decode(v)
        }
        return out
    }

    private fun decode(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&nbsp;", " ")

    private fun hostOf(origin: String): String = origin.substringAfter("://").substringBefore(':')

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}

private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
