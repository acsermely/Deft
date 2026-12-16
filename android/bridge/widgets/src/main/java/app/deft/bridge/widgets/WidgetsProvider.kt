package app.deft.bridge.widgets

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.WidgetsCatalog

/** The `widgets` bridge module group. */
class WidgetsProvider : BridgeModuleProvider {
    override val group = "widgets"

    override val catalog = WidgetsCatalog.catalog
}
