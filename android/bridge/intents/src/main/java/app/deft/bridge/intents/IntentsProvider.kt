package app.deft.bridge.intents

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.IntentsCatalog
import app.deft.bridge.modules.IntentsModule

/** The `intents` bridge module group. */
class IntentsProvider : BridgeModuleProvider {
    override val group = "intents"

    override val catalog = IntentsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "intents" to IntentsModule(host),
    )

    override val argSchemas = mapOf(
        "intents.open" to ArgSchema(stringMax = mapOf("url" to 8_192)),
        "intents.start" to ArgSchema(
            stringMax = mapOf("action" to 256, "type" to 256, "data" to 8_192),
        ),
        "intents.startForResult" to ArgSchema(
            stringMax = mapOf("action" to 256, "type" to 256, "data" to 8_192),
        ),
        "intents.share" to ArgSchema(
            stringMax = mapOf("title" to 256, "text" to 64 * 1024, "url" to 8_192),
            arrayMax = mapOf("files" to 10),
        ),
    )
}
