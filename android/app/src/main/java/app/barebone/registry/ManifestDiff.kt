package app.barebone.registry

import app.barebone.catalog.Capability

/**
 * What changed in an installed website's manifest since the last fetch. A new capability has no grant row, so its
 * first use asks for consent; a removed one loses its grant. Pure.
 */
object ManifestDiff {
    data class Caps(val added: List<String>, val removed: List<String>, val kept: List<String>)

    /** The fields shown by the launcher; a change updates the stored row. */
    data class Meta(
        val name: String,
        val startUrl: String,
        val scope: String,
        val iconUrl: String?,
        val themeColor: String?,
        val backgroundColor: String?,
        val display: String,
    )

    fun capabilities(old: List<String>, new: List<String>): Caps {
        val before = old.distinct()
        val after = new.distinct()
        return Caps(
            added = after.filter { it !in before },
            removed = before.filter { it !in after },
            kept = after.filter { it in before },
        )
    }

    fun metaChanged(old: Meta, new: Meta): Boolean = old != new

    /** The capability ids of a stored or fetched `barebone` member (null member: none). */
    fun ids(barebone: WebManifest.Barebone?): List<String> = barebone?.capabilities.orEmpty().map { it.id }

    /**
     * Standard web APIs a website asks for through the WebView prompt (camera, microphone, geolocation, protected
     * media, MIDI sysex). Every website counts them as declared, so their first use asks for consent like a bridge
     * capability, without a `barebone` member.
     */
    val WEB_PLATFORM: List<Capability> = listOf(
        Capability.CAMERA,
        Capability.MICROPHONE,
        Capability.LOCATION,
        Capability.MEDIA_DRM,
        Capability.MIDI,
    )

    /**
     * The capabilities a website's row declares: [WEB_PLATFORM] plus the `barebone` member's ids that this build's
     * catalog has. Unknown ids are returned separately (install refuses them; a later fetch ignores them).
     */
    fun declared(barebone: WebManifest.Barebone?): Pair<List<Capability>, List<String>> {
        val known = mutableListOf<Capability>()
        val unknown = mutableListOf<String>()
        for (id in ids(barebone)) {
            val cap = Capability.fromId(id)
            if (cap == null) unknown += id else known += cap
        }
        return (WEB_PLATFORM + known).distinct() to unknown
    }
}
