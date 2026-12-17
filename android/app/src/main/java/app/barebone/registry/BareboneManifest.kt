package app.barebone.registry

import app.barebone.flavor.FlavorFeatures
import app.barebone.catalog.Capability
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class BareboneCapabilityDecl(
    val id: String,
    val reason: String,
)

data class BareboneManifest(
    val barebone: Int,
    val id: String,
    val name: String,
    val version: String,
    val profile: String,
    val startUrl: String,
    val capabilities: List<Pair<Capability, String>>,
    val shortcuts: List<BareboneShortcut> = emptyList(),
    /** The module the host may run when the app is closed; null when not declared. */
    val background: BareboneBackground? = null,
    /** What other Android apps may open in this app ("Open with"); null when not declared. */
    val handles: BareboneHandles? = null,
    /** The page the launcher's live wallpaper shows (role `wallpaper`); null when not declared. */
    val wallpaper: BareboneWallpaper? = null,
    /** The page the launcher's keyboard shows (role `ime`, full build only); null when not declared. */
    val keyboard: BareboneKeyboard? = null,
    /** The app's widget page (role `widget`); stored, nothing on the home screen shows it. Null when not declared. */
    val widget: BareboneWidget? = null,
    /** Tools the on-device agent may call ([BareboneToolsParser]); empty when none are declared. */
    val tools: List<BareboneTool> = emptyList(),
    /** Websites (relying party ids) whose passkeys the app may use ([app.barebone.bridge.PasskeyPolicy]); empty when none. */
    val passkeyRpIds: List<String> = emptyList(),
    val license: String?,
    val source: String?,
)

/**
 * Manifest `background`. [module] is an absolute same-origin path ("/bg.js"; "./bg.js"
 * in the manifest is stored without the dot). [triggers] are the declared names, `periodic:N`
 * kept as written.
 */
data class BareboneBackground(val module: String, val triggers: List<String>)

/**
 * Manifest `wallpaper`. [page] is an absolute same-origin path ("/wallpaper.html";
 * "./wallpaper.html" in the manifest is stored without the dot).
 */
data class BareboneWallpaper(val page: String)

/**
 * Manifest `keyboard` (full build only). [page] is an absolute same-origin path ("/keyboard/index.html";
 * "./keyboard/index.html" in the manifest is stored without the dot). Same path rule as [BareboneWallpaper].
 */
data class BareboneKeyboard(val page: String)

/**
 * Manifest `widget`. [page] is an absolute same-origin path ("/widget.html"; "./widget.html" in the
 * manifest is stored without the dot), the same rule as [BareboneWallpaper]. [sizes] are the grid sizes the
 * page adapts to, from [BareboneManifestParser.WIDGET_SIZES].
 */
data class BareboneWidget(val page: String, val sizes: List<String>)

/**
 * Manifest `handles`. [mimeTypes] are `type/subtype` or a whole type (`image/` + star), never star/star,
 * [schemes] `web+name` or `mailto`, [links] https origins. Only the launcher's fixed aliases reach
 * an app (see `ui/handlers/HandlerAlias`): a declared `web+foo` other than `web+barebone` and every
 * `links` entry are accepted but inert, because Android intent filters are static.
 */
data class BareboneHandles(
    val mimeTypes: List<String> = emptyList(),
    val schemes: List<String> = emptyList(),
    val links: List<String> = emptyList(),
) {
    fun isEmpty(): Boolean = mimeTypes.isEmpty() && schemes.isEmpty() && links.isEmpty()
}

/** A launcher shortcut: long-press the app icon, pick it, the app opens at [url]. */
data class BareboneShortcut(val id: String, val name: String, val url: String)

object BareboneManifestParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val slug = Regex("^[a-z0-9-]{2,40}$")
    private val origin = Regex("^https://[a-z0-9.-]+(?::[0-9]{1,5})?$")

    /**
     * A public https origin: a dotted hostname with non-empty labels, optional port. No IP
     * literals, no localhost, no `*.barebone.internal` app origins. Used for the manifest `links`.
     */
    fun validNetworkOrigin(value: String): Boolean {
        if (!origin.matches(value)) return false
        val host = value.removePrefix("https://").substringBefore(':')
        if (!host.contains('.') || host.split('.').any { it.isEmpty() }) return false
        if (host == "localhost" || host.endsWith(".localhost")) return false
        if (host == "barebone.internal" || host.endsWith(".barebone.internal")) return false
        if (Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host)) return false
        return true
    }

    fun parse(raw: String): BareboneManifest {
        val root = json.parseToJsonElement(raw) as? JsonObject
            ?: throw IllegalArgumentException("manifest.json must be an object")
        if (root.containsKey("requiredCapabilities")) {
            throw IllegalArgumentException(
                "requiredCapabilities is rejected. Use capabilities: [{id, reason}] with ids from the bridge catalog.",
            )
        }
        val version1 = root["barebone"]?.jsonPrimitive?.content?.toIntOrNull()
            ?: throw IllegalArgumentException("manifest.json is missing barebone (must be 1)")
        if (version1 != 1) throw IllegalArgumentException("unsupported barebone version $version1")
        val id = root.str("id")
        if (!slug.matches(id)) throw IllegalArgumentException("id must be 2-40 chars [a-z0-9-]")
        val name = root.str("name")
        if (name.isBlank() || name.length > 30) throw IllegalArgumentException("name must be 1-30 chars")
        val version = root["version"]?.jsonPrimitive?.content ?: "0.0.0"
        val profile = root["profile"]?.jsonPrimitive?.content ?: "myapp"
        // "canvas" was the old editable home screen's profile; only my-apps are left.
        if (profile != "myapp") {
            throw IllegalArgumentException("profile must be myapp")
        }
        val startUrl = root["start_url"]?.jsonPrimitive?.content ?: "./index.html"
        val caps = mutableListOf<Pair<Capability, String>>()
        val capEl = root["capabilities"]
        if (capEl != null) {
            for (item in capEl.jsonArray) {
                val obj = item as? JsonObject ?: throw IllegalArgumentException("capability must be {id, reason}")
                val capId = obj["id"]?.jsonPrimitive?.content.orEmpty()
                val reason = obj["reason"]?.jsonPrimitive?.content.orEmpty()
                val cap = Capability.fromId(capId)
                    ?: throw IllegalArgumentException("unknown capability '$capId'")
                if (reason.length !in 10..140) {
                    throw IllegalArgumentException("capability reason for $capId must be 10-140 chars")
                }
                caps += cap to reason
            }
        }
        val shortcuts = parseShortcuts(root["shortcuts"])
        val background = parseBackground(root["background"])
        val handles = parseHandles(root["handles"])
        val wallpaper = parseWallpaper(root["wallpaper"])
        val keyboard = parseKeyboard(root["keyboard"])
        val widget = parseWidget(root["widget"])
        val tools = BareboneToolsParser.parse(root["tools"])
        val passkeyRpIds = app.barebone.bridge.PasskeyPolicy.parseManifest(root["passkeys"]).orEmpty()
        return BareboneManifest(
            barebone = version1,
            id = id,
            name = name,
            version = version,
            profile = profile,
            startUrl = startUrl,
            capabilities = caps,
            shortcuts = shortcuts,
            background = background,
            handles = handles,
            wallpaper = wallpaper,
            keyboard = keyboard,
            widget = widget,
            tools = tools,
            passkeyRpIds = passkeyRpIds,
            license = root["license"]?.jsonPrimitive?.content,
            source = root["source"]?.jsonPrimitive?.content,
        )
    }

    /** Trigger names a manifest may declare, besides `periodic:N`. */
    val BACKGROUND_TRIGGERS: Set<String> =
        setOf(
            "alarms", "notifications.action", "boot", "network", "charging", "push", "sync",
            "sms", "calls", "geofence", "notification", "screening",
        )
    const val MIN_PERIODIC_MINUTES = 15
    const val MAX_PERIODIC_MINUTES = 10_080
    private val periodic = Regex("^periodic:([0-9]{1,5})$")
    private val modulePath = Regex("^\\.?/[A-Za-z0-9._~/-]+\\.m?js$")

    /** Host paths an app may not claim: the runtime `/_barebone/`. */
    internal fun reservedPath(absolute: String): Boolean = absolute.lowercase().startsWith("/_barebone/")

    /**
     * `background.module`, a same-origin script path such as `./bg.js`: starts with
     * `./` or `/`, only `[A-Za-z0-9._~/-]`, ends in `.js` or `.mjs`, no `..`, `//` or `/_barebone/`.
     * Kept identical to barebone-lint FL713 (`validBackgroundModule` in tools/barebone-lint/src/index.js).
     */
    fun validBackgroundModule(path: String): Boolean = normalizeModulePath(path) != null

    /**
     * The absolute, dot-segment-free form of a valid module path (`./a/./b.js` and `/./a/b.js` both give
     * `/a/b.js`), or null when [path] is not valid. The `/_barebone/` check runs on this normalised form, so
     * `/./_barebone/x.js` cannot slip through. `%` is not in the allowed character set, so encoded forms
     * (`%2e%2e`, `%5f`) are refused. Kept identical to barebone-lint `normalizeModulePath`.
     */
    fun normalizeModulePath(path: String): String? {
        if (path.length > 256 || !modulePath.matches(path)) return null
        if (path.contains("..") || path.contains("//")) return null
        val absolute = path.removePrefix(".")
        val normalized = "/" + absolute.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
        if (reservedPath(normalized) || !normalized.matches(modulePath)) return null
        return normalized
    }

    /** One of [BACKGROUND_TRIGGERS] or `periodic:N` with N from 15 to 10080 minutes. */
    fun validBackgroundTrigger(value: String): Boolean {
        if (value in BACKGROUND_TRIGGERS) return true
        val minutes = periodic.matchEntire(value)?.groupValues?.get(1)?.toIntOrNull() ?: return false
        return minutes in MIN_PERIODIC_MINUTES..MAX_PERIODIC_MINUTES
    }

    /** Kept identical to barebone-lint FL713 (`scanBackground` in tools/barebone-lint/src/index.js). */
    fun parseBackground(element: kotlinx.serialization.json.JsonElement?): BareboneBackground? {
        if (element == null || element is kotlinx.serialization.json.JsonNull) return null
        val obj = element as? JsonObject
            ?: throw IllegalArgumentException("background must be {module, triggers}")
        val module = (obj["module"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("background.module must be a path like ./bg.js")
        if (!validBackgroundModule(module)) {
            throw IllegalArgumentException("background.module must be a same-origin .js path like ./bg.js")
        }
        val list = obj["triggers"] as? kotlinx.serialization.json.JsonArray
            ?: throw IllegalArgumentException("background.triggers must be an array")
        val triggers = list.mapNotNull { el ->
            val value = (el as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw IllegalArgumentException("background.triggers must be an array of names")
            if (!validBackgroundTrigger(value)) {
                throw IllegalArgumentException(
                    "unknown background trigger '$value' (periodic needs at least $MIN_PERIODIC_MINUTES minutes)",
                )
            }
            value
        }.distinct()
        if (triggers.count { it.startsWith("periodic:") } > 1) {
            throw IllegalArgumentException("background.triggers may hold one periodic entry")
        }
        return BareboneBackground(module.removePrefix("."), triggers)
    }

    private val pagePath = Regex("^\\.?/[A-Za-z0-9._~/-]+\\.html?$")

    /**
     * `wallpaper.page`, a same-origin page path such as `./wallpaper.html`: the same
     * rules as [validBackgroundModule], ending in `.html` or `.htm`.
     * Kept identical to barebone-lint FL715 (`validWallpaperPage` in tools/barebone-lint/src/index.js).
     */
    fun validWallpaperPage(path: String): Boolean {
        if (path.length > 256 || !pagePath.matches(path)) return false
        if (path.contains("..") || path.contains("//")) return false
        val absolute = path.removePrefix(".")
        return !reservedPath(absolute)
    }

    /** Kept identical to barebone-lint FL715 (`scanWallpaper` in tools/barebone-lint/src/index.js). */
    fun parseWallpaper(element: kotlinx.serialization.json.JsonElement?): BareboneWallpaper? {
        if (element == null || element is kotlinx.serialization.json.JsonNull) return null
        val obj = element as? JsonObject
            ?: throw IllegalArgumentException("wallpaper must be {page}")
        val page = (obj["page"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("wallpaper.page must be a path like ./wallpaper.html")
        if (!validWallpaperPage(page)) {
            throw IllegalArgumentException("wallpaper.page must be a same-origin .html path like ./wallpaper.html")
        }
        return BareboneWallpaper(page.removePrefix("."))
    }

    /**
     * `keyboard.page`, the page the launcher's keyboard (role `ime`) shows; the same path
     * rule as [validWallpaperPage]. Kept identical to barebone-lint FL716 (`scanKeyboard` in tools/barebone-lint/src/index.js).
     */
    fun parseKeyboard(element: kotlinx.serialization.json.JsonElement?): BareboneKeyboard? {
        if (element == null || element is kotlinx.serialization.json.JsonNull) return null
        val obj = element as? JsonObject
            ?: throw IllegalArgumentException("keyboard must be {page}")
        val page = (obj["page"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("keyboard.page must be a path like ./keyboard/index.html")
        if (!validWallpaperPage(page)) {
            throw IllegalArgumentException("keyboard.page must be a same-origin .html path like ./keyboard/index.html")
        }
        return BareboneKeyboard(page.removePrefix("."))
    }

    /** The grid sizes a widget may declare (columns x rows). */
    val WIDGET_SIZES = setOf("1x1", "2x1", "2x2", "4x1", "4x2")

    /**
     * `widget {page, sizes}`, the same page rule as [parseWallpaper] and a non-empty array of
     * [WIDGET_SIZES]. Kept identical to barebone-lint FL717 (`scanWidget` in tools/barebone-lint/src/index.js).
     */
    fun parseWidget(element: kotlinx.serialization.json.JsonElement?): BareboneWidget? {
        if (element == null || element is kotlinx.serialization.json.JsonNull) return null
        val obj = element as? JsonObject
            ?: throw IllegalArgumentException("widget must be {page, sizes}")
        val page = (obj["page"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("widget.page must be a path like ./widget.html")
        if (!validWallpaperPage(page)) {
            throw IllegalArgumentException("widget.page must be a same-origin .html path like ./widget.html")
        }
        val list = obj["sizes"] as? kotlinx.serialization.json.JsonArray
            ?: throw IllegalArgumentException("widget.sizes must be an array")
        val sizes = list.map { el ->
            val value = (el as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw IllegalArgumentException("widget.sizes must be an array of strings")
            if (value !in WIDGET_SIZES) throw IllegalArgumentException("unknown widget size '$value' (one of ${WIDGET_SIZES.joinToString()})")
            value
        }.distinct()
        if (sizes.isEmpty()) throw IllegalArgumentException("widget.sizes must not be empty")
        return BareboneWidget(page.removePrefix("."), sizes)
    }

    const val MAX_HANDLES = 16
    private val handleMime = Regex("^[a-z0-9][a-z0-9.+-]{0,62}/(\\*|[a-z0-9][a-z0-9.+-]{0,126})$")
    private val handleScheme = Regex("^web\\+[a-z]{1,32}$")

    /** `type/subtype` or `type/` + star, lowercase; star/star is refused. Kept identical to barebone-lint FL714. */
    fun validHandleMime(value: String): Boolean = handleMime.matches(value)

    /** `web+name` (lowercase letters) or `mailto`. Kept identical to barebone-lint FL714. */
    fun validHandleScheme(value: String): Boolean = value == "mailto" || handleScheme.matches(value)

    /**
     * `handles {mimeTypes?, schemes?, links?}`, each an array of at most [MAX_HANDLES]
     * strings; duplicates are kept once. An object with no entries is null. Kept identical to
     * barebone-lint FL714 (`scanHandles` in tools/barebone-lint/src/index.js).
     */
    fun parseHandles(element: kotlinx.serialization.json.JsonElement?): BareboneHandles? {
        if (element == null || element is kotlinx.serialization.json.JsonNull) return null
        val obj = element as? JsonObject
            ?: throw IllegalArgumentException("handles must be {mimeTypes?, schemes?, links?}")
        fun list(key: String, valid: (String) -> Boolean, what: String): List<String> {
            val el = obj[key]
            if (el == null || el is kotlinx.serialization.json.JsonNull) return emptyList()
            val arr = el as? kotlinx.serialization.json.JsonArray
                ?: throw IllegalArgumentException("handles.$key must be an array")
            if (arr.size > MAX_HANDLES) throw IllegalArgumentException("at most $MAX_HANDLES handles.$key")
            return arr.map { item ->
                val value = (item as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: throw IllegalArgumentException("handles.$key must be an array of strings")
                if (!valid(value)) throw IllegalArgumentException("invalid handles.$key entry '$value' ($what)")
                value
            }.distinct()
        }
        val handles = BareboneHandles(
            mimeTypes = list("mimeTypes", ::validHandleMime, "type/subtype or type/*, lowercase, not */*"),
            schemes = list("schemes", ::validHandleScheme, "web+name or mailto"),
            links = list("links", ::validNetworkOrigin, "an https origin"),
        )
        return handles.takeUnless { it.isEmpty() }
    }

    /** Kept identical to barebone-lint FL708 (`validShortcut` in tools/barebone-lint/src/index.js). */
    fun parseShortcuts(element: kotlinx.serialization.json.JsonElement?): List<BareboneShortcut> {
        if (element == null) return emptyList()
        val list = element as? kotlinx.serialization.json.JsonArray
            ?: throw IllegalArgumentException("shortcuts must be an array")
        if (list.size > 8) throw IllegalArgumentException("at most 8 shortcuts")
        return list.map { el ->
            val o = el as? JsonObject ?: throw IllegalArgumentException("each shortcut must be {id, name, url}")
            val id = o["id"]?.jsonPrimitive?.content.orEmpty()
            val name = o["name"]?.jsonPrimitive?.content.orEmpty()
            val url = o["url"]?.jsonPrimitive?.content.orEmpty()
            if (!Regex("^[a-z0-9-]{1,32}$").matches(id)) throw IllegalArgumentException("shortcut id must be 1-32 chars [a-z0-9-]")
            if (name.isBlank() || name.length > 30) throw IllegalArgumentException("shortcut name must be 1-30 chars")
            if (!validShortcutUrl(url)) throw IllegalArgumentException("shortcut url must be a same-origin path like ./#new")
            BareboneShortcut(id, name.trim(), url)
        }
    }

    fun validShortcutUrl(url: String): Boolean {
        if (url.length > 512) return false
        if (!(url.startsWith("./") || url.startsWith("/"))) return false
        if (url.startsWith("//") || url.contains("..") || url.contains('\\') || url.any { it.isWhitespace() }) return false
        return !reservedPath(url)
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content ?: throw IllegalArgumentException("manifest.json is missing $key")
}
