package app.barebone.registry

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * What an installed website's `barebone` member asks of the launcher beyond capabilities, in the launcher's own terms:
 * background triggers (the names [BareboneManifestParser.BACKGROUND_TRIGGERS] and `periodic:N`, as an app made in Barebone
 * declares them in `background.triggers`), the page a background run loads, and the file and link types it handles.
 * A website's manifest is not ours to refuse, so an entry that does not fit is dropped, never an error. Pure.
 */
object WebsiteBarebone {
    private val EVERY = Regex("^([0-9]{1,5})\\s*(m|min|h|d)?$")

    /**
     * `barebone.triggers`: `[{ "type": "push" }, { "type": "periodic", "every": "1h" }]`. A plain string (`"push"`,
     * `"periodic:60"`) is accepted too. `every` is minutes as a number, or `"<n>m"`, `"<n>h"`, `"<n>d"`; it must be
     * 15 minutes to 7 days. Only the first periodic entry counts.
     */
    fun triggers(barebone: WebManifest.Barebone?): List<String> {
        val out = mutableListOf<String>()
        for (el in barebone?.triggers.orEmpty()) {
            val name = when (el) {
                is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { el.isString }
                is JsonObject -> entry(el)
                else -> null
            } ?: continue
            if (!BareboneManifestParser.validBackgroundTrigger(name)) continue
            if (name.startsWith("periodic:") && out.any { it.startsWith("periodic:") }) continue
            if (name !in out) out += name
        }
        return out
    }

    private fun entry(o: JsonObject): String? {
        val type = (o["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return null
        if (type != "periodic") return type
        val minutes = every(o["every"] as? JsonPrimitive) ?: return null
        return "periodic:$minutes"
    }

    /** Minutes of an `every` value, or null when it is not one. */
    internal fun every(p: JsonPrimitive?): Int? {
        if (p == null) return null
        if (!p.isString) return p.intOrNull
        val m = EVERY.matchEntire(p.content.trim().lowercase()) ?: return null
        val n = m.groupValues[1].toIntOrNull() ?: return null
        return when (m.groupValues[2]) {
            "h" -> n * 60
            "d" -> n * 1440
            else -> n
        }
    }

    /**
     * The page a background run loads: `barebone.background.page` resolved against [manifestUrl] when it is on the
     * site's [origin], else [startUrl]. The page gets the bridge and the `background.trigger` event like the app.
     */
    fun backgroundPage(barebone: WebManifest.Barebone?, manifestUrl: String?, origin: String, startUrl: String): String {
        val page = ((barebone?.raw?.get("background") as? JsonObject)?.get("page") as? JsonPrimitive)
            ?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
            ?: return startUrl
        val base = manifestUrl?.takeIf { it.isNotBlank() } ?: startUrl
        val resolved = WebScope.resolve(base, page) ?: return startUrl
        return resolved.takeIf { WebScope.origin(it) == WebScope.origin(origin) } ?: startUrl
    }

    /**
     * `barebone.handles`, the same shape as an app's manifest `handles` (`mimeTypes`, `schemes`, `links`). A malformed
     * member counts as none.
     */
    fun handles(barebone: WebManifest.Barebone?): BareboneHandles? {
        val el = barebone?.handles ?: return null
        return runCatching { BareboneManifestParser.parseHandles(el) }.getOrNull()?.takeUnless { it.isEmpty() }
    }
}

private fun JsonArray?.orEmpty(): List<kotlinx.serialization.json.JsonElement> = this ?: emptyList()
