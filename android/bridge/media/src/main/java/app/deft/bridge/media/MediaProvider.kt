package app.deft.bridge.media

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.MediaCatalog
import app.deft.bridge.modules.MediaModule

/** The `media` bridge module group. */
class MediaProvider : BridgeModuleProvider {
    override val group = "media"

    override val catalog = MediaCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "media" to MediaModule(host),
    )

    override val argSchemas = mapOf(
        "media.query" to ArgSchema(
            stringMax = mapOf("kind" to 8, "since" to 20, "limit" to 8, "offset" to 12),
        ),
        "media.thumbnail" to ArgSchema(stringMax = mapOf("id" to 20, "kind" to 8, "size" to 4)),
        "media.read" to ArgSchema(stringMax = mapOf("id" to 20, "kind" to 8)),
    )
}
