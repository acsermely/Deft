package app.deft.bridge.apps

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.AppsCatalog
import app.deft.bridge.modules.AppsModule

/** The `apps` bridge module group. */
class AppsProvider : BridgeModuleProvider {
    override val group = "apps"

    override val catalog = AppsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "apps" to AppsModule(host),
    )

    override val argSchemas = mapOf(
        // Package names are at most 255 characters.
        "apps.list" to ArgSchema(),
        "apps.icon" to ArgSchema(stringMax = mapOf("package" to 256)),
        "apps.launch" to ArgSchema(stringMax = mapOf("package" to 256)),
    )
}
