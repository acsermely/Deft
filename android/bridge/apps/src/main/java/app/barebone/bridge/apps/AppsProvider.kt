package app.barebone.bridge.apps

import app.barebone.bridge.AppsSpec
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.AppsCatalog
import app.barebone.bridge.modules.AppsModule

/** The `apps` bridge module group. */
class AppsProvider : BridgeModuleProvider {
    override val group = "apps"

    override val catalog = AppsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "apps" to AppsModule(host, host.repository),
    )

    override val argSchemas = mapOf(
        // Package names are at most 255 characters.
        "apps.list" to ArgSchema(),
        "apps.icon" to ArgSchema(stringMax = mapOf("package" to 256)),
        "apps.launch" to ArgSchema(stringMax = mapOf("package" to 256)),
        "apps.webInstalled" to ArgSchema(arrayMax = mapOf("origins" to AppsSpec.MAX_ORIGINS)),
    )
}
