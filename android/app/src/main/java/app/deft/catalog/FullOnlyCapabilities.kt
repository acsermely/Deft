package app.deft.catalog

import app.deft.flavor.FlavorFeatures

/**
 * Capability ids only the full build of Deft has (sideloaded from deft.fyi). The Google Play build ships without
 * them and without the Android permissions and services they need.
 *
 * On the play build:
 * - installing or importing an app that declares one is refused ([app.deft.registry.InstallGate]): the user is
 *   told the app needs Deft Full;
 * - an app carried over from a full build keeps running: the id is dropped when its manifest is parsed, so it is
 *   never offered for a grant, and calls to its methods get `unsupported`.
 *
 * Ids that were never in Deft are not listed here and stay a hard error.
 */
object FullOnlyCapabilities {
    /** Generated from android/app/bridge/bridge-catalog.json (`"flavor": "full"`), see FullOnlyIds.kt. */
    val ids: Set<String> = FULL_ONLY_IDS

    /**
     * Background triggers only full-only capabilities can fire, with the capability each belongs to. The lint
     * list of trigger names is checked against this and DeftManifest's base set by a deft-lint test.
     */
    val triggers: Map<String, String> = mapOf(
        "sms" to "sms.read",
        "calls" to "calls.control",
        "geofence" to "location.background",
        "notification" to "notifications.listen",
        "screening" to "calls.screen",
    )

    fun isFullOnly(id: String): Boolean = id in ids

    /** True when this build drops the full-only capability [id] (the play build). The one place that decides it. */
    fun droppedHere(id: String): Boolean = !FlavorFeatures.FULL && isFullOnly(id)

    /** True when this build has [id]: every capability id, and every full-only one on the full build. */
    fun inThisBuild(id: String): Boolean = !droppedHere(id)

    /** A background trigger is in this build unless the capability it fires is dropped here. */
    fun triggerInThisBuild(name: String): Boolean = triggers[name]?.let { inThisBuild(it) } ?: true

    /** What [id] is called for people: the capability title, else the id. */
    fun title(id: String): String = Capability.entries.firstOrNull { it.id == id }?.title ?: id
}
