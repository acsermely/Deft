package app.deft.bridge.audio

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.AudioCatalog

/** The `audio` bridge module group. */
class AudioProvider : BridgeModuleProvider {
    override val group = "audio"

    override val catalog = AudioCatalog.catalog
}
