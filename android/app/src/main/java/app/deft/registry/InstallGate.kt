package app.deft.registry

import app.deft.catalog.FullOnlyCapabilities
import app.deft.flavor.FlavorFeatures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Whether this build can install an app, judged from its raw manifest.json before anything is copied or granted.
 * The play build refuses an app that declares a capability only the full build has ([FullOnlyCapabilities]), a
 * background trigger only those capabilities fire, or a `keyboard` page. The full build lets everything through;
 * [DeftManifest.parse] still checks the rest.
 *
 * Used by every way an app comes in: a hosted site ([app.deft.workspace.MyAppsStore.prepareInstall]), a folder
 * from Documents/myapps, and the agent's Apply. An app that is already installed is not removed: its full-only
 * ids are dropped when the manifest is parsed and its dashboard page says it needs Deft Full.
 */
object InstallGate {
    const val TITLE = "Needs Deft Full"
    const val DOWNLOAD_URL = "https://deft.fyi"

    /** The refusal for one manifest: the app's name (null when it has none) and what in it only Deft Full has. */
    internal class Refusal(val appName: String?, val ids: List<String>)

    /**
     * The refusal for [manifestJson] in a build that is [full] or not, or null when the build installs it. The text
     * is parsed once. Text that is not a JSON object is left to the real parser.
     */
    internal fun refusal(manifestJson: String, full: Boolean = FlavorFeatures.FULL): Refusal? {
        if (full) return null
        val root = runCatching { Json.parseToJsonElement(manifestJson) as? JsonObject }.getOrNull() ?: return null
        val ids = fullOnlyIds(root)
        if (ids.isEmpty()) return null
        val name = (root["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return Refusal(name, ids)
    }

    /** What in [root] only the full build has, in manifest order, without repeats. */
    fun fullOnlyIds(root: JsonObject): List<String> {
        val out = LinkedHashSet<String>()
        (root["capabilities"] as? JsonArray)?.forEach { item ->
            val id = ((item as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull
            if (id != null && FullOnlyCapabilities.isFullOnly(id)) out += id
        }
        val triggers = ((root["background"] as? JsonObject)?.get("triggers") as? JsonArray).orEmpty()
        for (t in triggers) {
            val name = (t as? JsonPrimitive)?.contentOrNull ?: continue
            // A trigger implies its capability; name the capability, which is what the user can look up.
            FullOnlyCapabilities.triggers[name]?.let { out += it }
        }
        if (root["keyboard"] != null) out += "ime"
        return out.toList()
    }

    /** "<App> uses <names>, which only the full version of Deft supports. Download Deft Full from deft.fyi." */
    fun message(appName: String, ids: List<String>): String {
        val names = ids.map { FullOnlyCapabilities.title(it) }.distinct()
        val list = when (names.size) {
            0 -> "capabilities"
            1 -> names[0]
            else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
        }
        return "${appName.ifBlank { "This app" }} uses $list, which only the full version of Deft supports. " +
            "Download Deft Full from ${DOWNLOAD_URL.removePrefix("https://")}."
    }

    /** Thrown where an install path can only fail with a message; the UI shows [TITLE], the message and a link. */
    class NeedsFullException(val appName: String, val ids: List<String>) : IllegalStateException(message(appName, ids))

    /** Throws [NeedsFullException] when [manifestJson] is refused here. */
    fun require(manifestJson: String, fallbackName: String) {
        val refused = refusal(manifestJson) ?: return
        throw NeedsFullException(refused.appName ?: fallbackName, refused.ids)
    }
}
