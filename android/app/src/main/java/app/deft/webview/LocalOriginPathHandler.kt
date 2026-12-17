package app.deft.webview

import android.content.res.AssetManager
import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import app.deft.registry.DeftManifestParser
import app.deft.workspace.AppTree
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves a local-origin app (`https://<id>.app.deft.internal`): an app the agent made or edits, with the
 * `/_deft/v1/` runtime and the launcher's CSP on every response.
 * Installed websites never come here; they load from their own origin.
 */
class LocalOriginPathHandler(
    private val dir: File,
    /** What the CSP allows; built by [CspBuilder]. */
    private val policy: CspPolicy = CspPolicy(),
    /** The app this handler serves; scopes `/_deft/v1/picked/` (see [PickedMedia]). Null disables it. */
    private val webAppId: String? = null,
) : WebViewAssetLoader.PathHandler {
    private val tree = AppTree(dir)
    // Built eagerly: a policy the builder refuses fails here, not on every response.
    private val csp: String = CspBuilder.build(policy)

    private val cssHeaders: Map<String, String> by lazy { headerMap("no-store") }
    private val otherHeaders: Map<String, String> by lazy { headerMap("max-age=0") }

    override fun handle(path: String): WebResourceResponse? {
        return try {
            var rel = path.trimStart('/')
            if (rel.isEmpty() || rel.endsWith("/")) {
                rel = rel.trimEnd('/') + if (rel.isEmpty()) "index.html" else "/index.html"
            }
            if (rel.contains("..")) return notFound()
            if (rel == "_deft/v1/theme.css" || rel.startsWith("_deft/v1/theme.css?")) {
                val css = themeCss()
                return WebResourceResponse(
                    "text/css",
                    "utf-8",
                    200,
                    "OK",
                    headers("text/css"),
                    ByteArrayInputStream(css),
                )
            }
            // The host page of a background run; generated from the manifest `background`.
            if (rel == BACKGROUND_PAGE || rel.startsWith("$BACKGROUND_PAGE?")) return backgroundPage()
            // The host page of an agent tool run; only the tool runner loads it.
            if (rel == TOOL_PAGE || rel.startsWith("$TOOL_PAGE?")) return toolPage()
            // The host page of an agent unit-test run (apps.test); it imports the app's *.test.js files.
            if (rel == TEST_PAGE || rel.startsWith("$TEST_PAGE?")) return toolPage(testHtml())
            if (rel.startsWith("_deft/v1/picked/")) return servePicked(rel.removePrefix("_deft/v1/picked/").substringBefore('?'))
            if (rel.startsWith("_deft/v1/")) {
                val name = rel.removePrefix("_deft/v1/").substringBefore('?')
                val flat = name.isNotEmpty() && !name.contains("..") && !name.contains('/')
                if (flat || FONT_FILE.matches(name)) {
                    val bytes = runtimeAsset(name)
                    if (bytes != null) {
                        val mime = guessMime(name)
                        return WebResourceResponse(
                            mime,
                            "utf-8",
                            200,
                            "OK",
                            headers(mime),
                            ByteArrayInputStream(bytes),
                        )
                    }
                }
                return notFound()
            }
            // Reserved: only /_deft/v1/ is served (above); other /_deft/ paths never reach app files.
            if (rel.startsWith("_deft/")) return notFound()
            val file = tree.resolve(rel) ?: return notFound()
            if (file.length() > MAX_BYTES) return notFound()
            val mime = guessMime(file.name)
            val encoding = if (mime.startsWith("text/") || mime.contains("json") || mime.contains("javascript")) {
                "utf-8"
            } else {
                null
            }
            if (mime == "text/html") {
                val text = file.readText()
                val html = withFontPreload(withWidgetElements(text))
                if (html !== text) {
                    return WebResourceResponse(mime, encoding, 200, "OK", headers(mime), ByteArrayInputStream(html.toByteArray()))
                }
            }
            WebResourceResponse(mime, encoding, 200, "OK", headers(mime), file.inputStream())
        } catch (_: Exception) {
            notFound()
        }
    }

    private fun withWidgetElements(html: String): String = injectWidgetElements(html)

    /**
     * Preloads the one font every design-system page needs (Geist text) so first paint does not
     * wait for the stylesheet. Only pages that link the runtime base.css get it. Returns [html]
     * itself when nothing changes, so callers can tell.
     */
    private fun withFontPreload(html: String): String {
        if (!BASE_CSS.containsMatchIn(html) || FONT_PRELOAD_MARK.containsMatchIn(html)) return html
        val tag = "<link rel=\"preload\" as=\"font\" type=\"font/woff2\" crossorigin href=\"/_deft/v1/fonts/geist.woff2\">"
        val head = HEAD_TAG.find(html) ?: return html
        return html.substring(0, head.range.last + 1) + tag + html.substring(head.range.last + 1)
    }

    /**
     * `<script type="module" src="<module>">` and nothing else, so the page runs under
     * the app's normal CSP without an inline script. 404 when the manifest declares no module.
     */
    private fun backgroundPage(): WebResourceResponse {
        val manifest = tree.manifestFile()
        if (!manifest.isFile) return notFound()
        val module = runCatching { DeftManifestParser.parse(manifest.readText()).background?.module }.getOrNull()
            ?: return notFound()
        val html = backgroundHtml(module)
        return WebResourceResponse(
            "text/html",
            "utf-8",
            200,
            "OK",
            headers("text/html"),
            ByteArrayInputStream(html.toByteArray()),
        )
    }

    private fun toolPage(html: String = toolHtml()): WebResourceResponse =
        WebResourceResponse("text/html", "utf-8", 200, "OK", headers("text/html"), ByteArrayInputStream(html.toByteArray()))

    /**
     * A file this app picked with `files.pickMedia`, streamed from its content URI. Only this app's own tokens
     * resolve; the response keeps the app CSP so the page cannot run it as a script or document.
     *
     * DEVICE-UNCHECKED (picked media): pick a photo in the gallery sample and check it shows in the grid, also
     * after the picker closes and after the app is reopened (a content grant may end with the picker).
     */
    private fun servePicked(token: String): WebResourceResponse {
        val entry = PickedMedia.lookup(webAppId, token) ?: return notFound()
        // Media only: a picked file must never load as a document on this origin, whatever its real content.
        if (!PickedMedia.isServableMime(entry.mime)) return notFound()
        val resolver = app.deft.DeftApp.instance.contentResolver
        val stream = resolver.openInputStream(Uri.parse(entry.uri)) ?: return notFound()
        // sandbox and nosniff: even a mislabelled file renders as inert media, never as a page on this origin.
        val headers = mapOf(
            "Content-Security-Policy" to "sandbox",
            "X-Content-Type-Options" to "nosniff",
            "Cache-Control" to "max-age=0",
        )
        return WebResourceResponse(entry.mime.substringBefore(';').trim().lowercase(), null, 200, "OK", headers, stream)
    }

    private fun headers(mime: String): Map<String, String> =
        if (mime == "text/css") cssHeaders else otherHeaders

    private fun headerMap(cache: String): Map<String, String> = mapOf(
        "Content-Security-Policy" to csp,
        "X-Content-Type-Options" to "nosniff",
        "Cache-Control" to cache,
    )

    private fun notFound(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            404,
            "Not Found",
            headers("text/plain"),
            ByteArrayInputStream(ByteArray(0)),
        )

    companion object {
        private const val MAX_BYTES = 32L * 1024 * 1024

        /** Path (without the leading slash) of the background host page. */
        const val BACKGROUND_PAGE = "_deft/v1/background.html"

        /** The page an agent tool run loads (see [toolHtml]). */
        const val TOOL_PAGE = "_deft/v1/tool.html"

        fun toolHtml(): String =
            "<!doctype html><html><head><meta charset=\"utf-8\"><title>tool</title>" +
                "<script type=\"module\" src=\"/_deft/v1/tool-runner.js\"></script></head><body></body></html>"

        /** The page an agent unit-test run loads (see AppTests). */
        const val TEST_PAGE = "_deft/v1/test.html"

        fun testHtml(): String =
            "<!doctype html><html><head><meta charset=\"utf-8\"><title>test</title>" +
                "<script type=\"module\" src=\"/_deft/v1/test-runner.js\"></script></head><body></body></html>"

        /** [module] passed [DeftManifestParser.validBackgroundModule], so it needs no escaping. */
        fun backgroundHtml(module: String): String =
            "<!doctype html><html><head><meta charset=\"utf-8\"><title>background</title>" +
                "<script type=\"module\" src=\"$module\"></script></head><body></body></html>"

        fun loader(
            dir: File,
            host: String,
            policy: CspPolicy = CspPolicy(),
            webAppId: String? = null,
        ): WebViewAssetLoader =
            WebViewAssetLoader.Builder()
                .setDomain(host)
                .setHttpAllowed(false)
                .addPathHandler("/", LocalOriginPathHandler(dir, policy, webAppId))
                .build()

        private val ELEMENTS_REF = Regex("/_deft/v1/elements\\.js|deft-runtime/v1/elements\\.js|/_deft/v1/motion\\.js")
        private const val ELEMENTS_TAG = "<script type=\"module\" src=\"/_deft/v1/elements.js\"></script>"

        /**
         * A page with `<deft-widget` that never loads elements.js would show a blank, dead element; add the
         * runtime script (same origin, allowed by script-src 'self'). Returns [html] itself when unchanged.
         */
        internal fun injectWidgetElements(html: String): String {
            if (!html.contains("<deft-widget", ignoreCase = true) || ELEMENTS_REF.containsMatchIn(html)) return html
            val head = HEAD_TAG.findAll(html).firstOrNull()
            val close = Regex("</head\\s*>", RegexOption.IGNORE_CASE).find(html)
            if (close != null) return html.substring(0, close.range.first) + ELEMENTS_TAG + html.substring(close.range.first)
            val body = Regex("<body\\b[^>]*>", RegexOption.IGNORE_CASE).find(html)
            if (body != null) return html.substring(0, body.range.last + 1) + ELEMENTS_TAG + html.substring(body.range.last + 1)
            if (head != null) return html.substring(0, head.range.last + 1) + ELEMENTS_TAG + html.substring(head.range.last + 1)
            return ELEMENTS_TAG + html
        }

        private val HEAD_TAG = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE)

        private val BASE_CSS = Regex("/_deft/v1/base\\.css|deft-runtime/v1/base\\.css")
        private val FONT_PRELOAD_MARK = Regex("rel=\"preload\"[^>]*/_deft/v1/fonts/")
        private val FONT_FILE = Regex("fonts/[a-z0-9-]+\\.woff2")

        @Volatile
        var assets: AssetManager? = null

        private val runtimeCache = ConcurrentHashMap<String, ByteArray>()
        @Volatile private var themeCache: ByteArray? = null
        @Volatile private var themeStamp = ""

        fun hostOfOrigin(origin: String): String = Uri.parse(origin).host ?: origin.substringAfter("://")

        private fun themeCss(): ByteArray {
            val css = DeftRuntimeTheme.css()
            val cached = themeCache
            if (cached != null && themeStamp == css) return cached
            val bytes = css.toByteArray()
            themeCache = bytes
            themeStamp = css
            return bytes
        }

        private fun runtimeAsset(name: String): ByteArray? {
            runtimeCache[name]?.let { return it }
            val manager = assets ?: return null
            val bytes = runCatching { manager.open("deft-runtime/v1/$name").use { it.readBytes() } }.getOrNull()
                ?: return null
            runtimeCache[name] = bytes
            return bytes
        }

        private fun guessMime(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "html", "htm" -> "text/html"
                "css" -> "text/css"
                "js", "mjs" -> "text/javascript"
                "json", "webmanifest" -> "application/json"
                "svg" -> "image/svg+xml"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "woff" -> "font/woff"
                "woff2" -> "font/woff2"
                "wasm" -> "application/wasm"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            }
        }
    }
}
