package app.deft.bridge.intents

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.IntentsCatalog

/** The `intents` bridge module group. */
class IntentsProvider : BridgeModuleProvider {
    override val group = "intents"

    override val catalog = IntentsCatalog.catalog
}
