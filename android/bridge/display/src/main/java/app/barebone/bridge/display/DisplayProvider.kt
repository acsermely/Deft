package app.barebone.bridge.display

import app.barebone.bridge.modules.DisplayModule
import app.barebone.bridge.gen.DisplayCatalog
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider

/** The `display` bridge module: keep-awake, orientation, print, secure window, overlay hiding. */
class DisplayProvider : BridgeModuleProvider {
    override val group = "display"

    override val catalog = DisplayCatalog.catalog

    override fun modules(host: BridgeHost) = DisplayModule().let { m -> listOf("display" to m, "android.display" to m) }

    override val argSchemas = mapOf(
        "display.keepScreenOn" to ArgSchema(stringMax = mapOf("on" to 8)),
        "display.setOrientation" to ArgSchema(stringMax = mapOf("orientation" to 32)),
        "display.print" to ArgSchema(stringMax = mapOf("title" to 256)),
        "android.display.secure" to ArgSchema(stringMax = mapOf("on" to 8)),
        "android.display.hideOverlays" to ArgSchema(stringMax = mapOf("on" to 8)),
    )
}
