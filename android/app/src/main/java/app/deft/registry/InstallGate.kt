package app.deft.registry

import app.deft.catalog.Capability
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Whether this build can install an app, judged from its raw manifest.json before anything is copied or granted.
 * An app that declares a capability this build's catalog does not contain is refused; [DeftManifest.parse] still
 * checks the rest.
 *
 * Used by every way an app comes in: a hosted site ([app.deft.workspace.MyAppsStore.prepareInstall]), a folder
 * from Documents/myapps, and the agent's Apply.
 */
object InstallGate {
    const val TITLE = "Cannot install"

    /** The refusal for one manifest: the app's name (null when it has none) and the capability ids this build lacks. */
    internal class Refusal(val appName: String?, val ids: List<String>)

    /** The refusal for [manifestJson], or null when the build installs it. Text that is not a JSON object is left to the real parser. */
    internal fun refusal(manifestJson: String): Refusal? {
        val root = runCatching { Json.parseToJsonElement(manifestJson) as? JsonObject }.getOrNull() ?: return null
        val ids = unknownIds(root)
        if (ids.isEmpty()) return null
        val name = (root["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return Refusal(name, ids)
    }

    /** The declared capability ids in [root] that are not in the catalog, in manifest order, without repeats. */
    fun unknownIds(root: JsonObject): List<String> {
        val out = LinkedHashSet<String>()
        (root["capabilities"] as? JsonArray)?.forEach { item ->
            val id = ((item as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull
            if (id != null && Capability.fromId(id) == null) out += id
        }
        return out.toList()
    }

    /** "<App> uses <ids>, which this build does not have." */
    fun message(appName: String, ids: List<String>): String {
        val list = when (ids.size) {
            0 -> "capabilities"
            1 -> ids[0]
            else -> ids.dropLast(1).joinToString(", ") + " and " + ids.last()
        }
        return "${appName.ifBlank { "This app" }} uses $list, which this build does not have."
    }

    /** Thrown where an install path can only fail with a message; the UI shows [TITLE] and the message. */
    class InstallRefusedException(val appName: String, val ids: List<String>) : IllegalStateException(message(appName, ids))

    /** Throws [InstallRefusedException] when [manifestJson] is refused here. */
    fun require(manifestJson: String, fallbackName: String) {
        val refused = refusal(manifestJson) ?: return
        throw InstallRefusedException(refused.appName ?: fallbackName, refused.ids)
    }
}
