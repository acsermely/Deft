package app.deft.bridge.media

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.MediaCatalog

/** The `media` bridge module group. */
class MediaProvider : BridgeModuleProvider {
    override val group = "media"

    override val catalog = MediaCatalog.catalog
}
