package app.deft.bridge.usage

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.UsageCatalog
import app.deft.bridge.modules.UsageModule

/** The `usage` bridge module group. */
class UsageProvider : BridgeModuleProvider {
    override val group = "usage"

    override val catalog = UsageCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "android.usage" to UsageModule(host),
    )

    // Package names are at most 255 characters; usage times are epoch milliseconds.
    override val argSchemas = mapOf("android.usage.stats" to ArgSchema(stringMax = mapOf("sinceMs" to 20, "untilMs" to 20)))
}
