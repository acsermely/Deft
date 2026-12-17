package app.barebone.bridge.widgets

import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.WidgetsCatalog
import app.barebone.bridge.modules.WidgetsModule

/** The `widgets` bridge module group. */
class WidgetsProvider : BridgeModuleProvider {
    override val group = "widgets"

    override val catalog = WidgetsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "widgets" to WidgetsModule(host),
    )

    override val argSchemas = mapOf(
        "widgets.update" to ArgSchema(stringMax = mapOf("id" to 32, "title" to 40, "text" to 120, "value" to 16, "url" to 8_192)),
        "widgets.remove" to ArgSchema(stringMax = mapOf("id" to 32)),
        "widgets.list" to ArgSchema(),
    )
}
