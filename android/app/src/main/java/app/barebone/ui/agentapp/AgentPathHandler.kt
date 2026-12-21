package app.barebone.ui.agentapp

import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import app.barebone.BareboneApp
import app.barebone.ui.settings.SettingsPathHandler
import app.barebone.ui.settings.SettingsPathHandler.Target
import app.barebone.webview.LocalOriginPathHandler
import java.io.ByteArrayInputStream

/**
 * Serves the Barebone agent page (`https://agent.barebone.internal`) from `assets/agent-app/`, plus the
 * `/_barebone/v1/` runtime. Nothing else: every other path is a 404, and the CSP allows no network at all.
 *
 * The routing and traversal rules are the Settings page's ([SettingsPathHandler.resolve]); only the asset folder, the
 * origin and the CSP differ (the agent page also shows thumbnails of attached images, served from `/thumb/<token>`).
 */
class AgentPathHandler(
    private val pageAsset: (String) -> ByteArray? = Companion::readPageAsset,
    private val runtimeAsset: (String) -> ByteArray? = LocalOriginPathHandler.Companion::runtimeAsset,
    private val theme: () -> ByteArray = LocalOriginPathHandler.Companion::themeCss,
    private val thumb: (String) -> ByteArray? = AgentThumbs::bytes,
) : WebViewAssetLoader.PathHandler {

    override fun handle(path: String): WebResourceResponse? {
        return try {
            // Thumbnails of attached images: `/thumb/<token>` only, the token checked against the cache.
            thumbToken(path)?.let { token ->
                val bytes = thumb(token) ?: return notFound()
                return respond("image/jpeg", bytes, "public, max-age=31536000, immutable")
            }
            when (val target = resolve(path)) {
                Target.NotFound -> notFound()
                Target.Theme -> respond("text/css", theme(), "no-store")
                is Target.Runtime -> {
                    val bytes = runtimeAsset(target.name) ?: return notFound()
                    respond(LocalOriginPathHandler.guessMime(target.name), bytes, "max-age=0")
                }
                is Target.Asset -> {
                    val bytes = pageAsset(target.rel) ?: return notFound()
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
        const val HOST = "agent.barebone.internal"
        const val ORIGIN = "https://$HOST"

        /** No network of any kind: the page talks to the app only through the `bbAgent` message channel. */
        const val CSP = "default-src 'self'; img-src 'self' data: blob:; style-src 'self'; script-src 'self'; " +
            "connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"

        /** The one dynamic path: a thumbnail token (hex nonce, dash, digits). Anything else under /thumb/ is a 404. */
        private val THUMB = Regex("/?thumb/([0-9a-f]{16}-[0-9]{1,18})")

        /** The token of a `/thumb/<token>` path, or null when [path] is anything else. */
        fun thumbToken(path: String): String? = THUMB.matchEntire(path)?.groupValues?.get(1)

        fun headers(cache: String): Map<String, String> = mapOf(
            "Content-Security-Policy" to CSP,
            "X-Content-Type-Options" to "nosniff",
            "Cache-Control" to cache,
        )

        /** [path] as WebViewAssetLoader hands it over: leading slash, no query. Same rules as the Settings page. */
        fun resolve(path: String): Target = SettingsPathHandler.resolve(path)

        fun loader(): WebViewAssetLoader =
            WebViewAssetLoader.Builder()
                .setDomain(HOST)
                .setHttpAllowed(false)
                .addPathHandler("/", AgentPathHandler())
                .build()

        private fun readPageAsset(rel: String): ByteArray? =
            runCatching { BareboneApp.instance.assets.open("agent-app/$rel").use { it.readBytes() } }.getOrNull()
    }
}
