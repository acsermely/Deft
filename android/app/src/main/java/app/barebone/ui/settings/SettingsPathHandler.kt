package app.barebone.ui.settings

import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import app.barebone.BareboneApp
import app.barebone.webview.LocalOriginPathHandler
import java.io.ByteArrayInputStream

/**
 * Serves the Settings page (`https://settings.barebone.internal`) from `assets/settings/`, plus the `/_barebone/v1/`
 * runtime. Nothing else: every other path is a 404, and the CSP allows no network at all.
 *
 * The origin is deliberately not under `.app.barebone.internal`, so no app id can ever collide with it.
 * [resolve] holds the routing (and the traversal rules) without any Android type, so the JVM tests cover it.
 */
class SettingsPathHandler(
    private val settingsAsset: (String) -> ByteArray? = Companion::readSettingsAsset,
    private val runtimeAsset: (String) -> ByteArray? = LocalOriginPathHandler.Companion::runtimeAsset,
    private val theme: () -> ByteArray = LocalOriginPathHandler.Companion::themeCss,
) : WebViewAssetLoader.PathHandler {

    /** What a request path means. */
    sealed class Target {
        object NotFound : Target()
        object Theme : Target()
        data class Runtime(val name: String) : Target()
        data class Asset(val rel: String) : Target()
    }

    override fun handle(path: String): WebResourceResponse? {
        return try {
            when (val target = resolve(path)) {
                Target.NotFound -> notFound()
                Target.Theme -> respond("text/css", theme(), "no-store")
                is Target.Runtime -> {
                    val bytes = runtimeAsset(target.name) ?: return notFound()
                    respond(LocalOriginPathHandler.guessMime(target.name), bytes, "max-age=0")
                }
                is Target.Asset -> {
                    val bytes = settingsAsset(target.rel) ?: return notFound()
                    respond(LocalOriginPathHandler.guessMime(target.rel), bytes, "max-age=0")
                }
            }
        } catch (_: Exception) {
            notFound()
        }
    }

    private fun respond(mime: String, bytes: ByteArray, cache: String): WebResourceResponse {
        val encoding = if (mime.startsWith("text/") || mime.contains("json") || mime.contains("javascript")) "utf-8" else null
        return WebResourceResponse(mime, encoding, 200, "OK", headers(cache), ByteArrayInputStream(bytes))
    }

    private fun notFound(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers("no-store"), ByteArrayInputStream(ByteArray(0)))

    companion object {
        const val HOST = "settings.barebone.internal"
        const val ORIGIN = "https://$HOST"

        /** No network of any kind: the page talks to the app only through the `bbSettings` message channel. */
        const val CSP = "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; " +
            "connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"

        private const val RUNTIME = "_barebone/v1/"
        private const val THEME = "_barebone/v1/theme.css"
        private val SEGMENT = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

        fun headers(cache: String): Map<String, String> = mapOf(
            "Content-Security-Policy" to CSP,
            "X-Content-Type-Options" to "nosniff",
            "Cache-Control" to cache,
        )

        /** [path] as WebViewAssetLoader hands it over: leading slash, no query. */
        fun resolve(path: String): Target {
            var rel = path.removePrefix("/").substringBefore('?').substringBefore('#')
            if (rel.isEmpty()) rel = "index.html"
            if (rel.contains("..") || rel.contains('\\') || rel.contains('%') || rel.contains('\u0000')) return Target.NotFound
            if (rel == THEME) return Target.Theme
            if (rel.startsWith(RUNTIME)) {
                val name = rel.removePrefix(RUNTIME)
                val flat = name.isNotEmpty() && !name.contains('/')
                return if (flat || LocalOriginPathHandler.FONT_FILE.matches(name)) Target.Runtime(name) else Target.NotFound
            }
            // Every other /_barebone/ path is reserved.
            if (rel.startsWith("_barebone/")) return Target.NotFound
            // The page's own files: flat, or one folder deep.
            val parts = rel.split('/')
            if (parts.size > 2 || parts.any { !SEGMENT.matches(it) }) return Target.NotFound
            return Target.Asset(rel)
        }

        fun loader(): WebViewAssetLoader =
            WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .setHttpAllowed(false)
                .addPathHandler("/", SettingsPathHandler())
                .build()

        private fun readSettingsAsset(rel: String): ByteArray? =
            runCatching { BareboneApp.instance.assets.open("settings/$rel").use { it.readBytes() } }.getOrNull()
    }
}
