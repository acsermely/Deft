package app.barebone.bridge.background

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.MediaSessionSpec
import app.barebone.bridge.gen.BackgroundCatalog
import app.barebone.bridge.modules.BackgroundModule
import app.barebone.bridge.modules.ForegroundModule
import app.barebone.bridge.modules.MediaSessionModule

/** The `background` bridge module group. */
class BackgroundProvider : BridgeModuleProvider {
    override val group = "background"

    override val catalog = BackgroundCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "background" to BackgroundModule(host),
        "foreground" to ForegroundModule(host),
        "media" to MediaSessionModule(host),
    )

    override val argSchemas = mapOf(
        // ArtworkUrl may be a data: image (MediaSessionSpec.ARTWORK_URL_MAX); eight action names.
        "media.setMetadata" to ArgSchema(
            stringMax = mapOf(
                "title" to 256, "artist" to 256, "album" to 256,
                "artworkUrl" to MediaSessionSpec.ARTWORK_URL_MAX, "durationMs" to 16,
            ),
        ),
        "media.setState" to ArgSchema(stringMax = mapOf("state" to 16, "positionMs" to 16, "rate" to 16)),
        "media.setActions" to ArgSchema(arrayMax = mapOf("actions" to 8)),
        "media.release" to ArgSchema(),
        "background.done" to ArgSchema(),
        // Type is one of five short names; title and text show in the notification.
        "foreground.start" to ArgSchema(stringMax = mapOf("type" to 20, "title" to 80, "text" to 200)),
        "foreground.update" to ArgSchema(stringMax = mapOf("title" to 80, "text" to 200)),
        "foreground.stop" to ArgSchema(),
    )
}
