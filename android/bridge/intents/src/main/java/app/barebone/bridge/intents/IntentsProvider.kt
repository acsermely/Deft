package app.barebone.bridge.intents

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.IntentsCatalog
import app.barebone.bridge.modules.IntentsModule

/** The `intents` bridge module group. */
class IntentsProvider : BridgeModuleProvider {
    override val group = "intents"

    override val catalog = IntentsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "android.intents" to IntentsModule(host),
    )

    override val argSchemas = mapOf(
        "android.intents.open" to ArgSchema(stringMax = mapOf("url" to 8_192)),
        "android.intents.start" to ArgSchema(
            stringMax = mapOf("action" to 256, "type" to 256, "data" to 8_192),
        ),
        "android.intents.startForResult" to ArgSchema(
            stringMax = mapOf("action" to 256, "type" to 256, "data" to 8_192),
        ),
        "android.intents.share" to ArgSchema(
            stringMax = mapOf("title" to 256, "text" to 64 * 1024, "url" to 8_192),
            arrayMax = mapOf("files" to 10),
        ),
    )
}
