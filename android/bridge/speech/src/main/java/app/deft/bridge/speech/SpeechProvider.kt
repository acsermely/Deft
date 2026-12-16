package app.deft.bridge.speech

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.SpeechCatalog

/** The `speech` bridge module group. */
class SpeechProvider : BridgeModuleProvider {
    override val group = "speech"

    override val catalog = SpeechCatalog.catalog
}
