package app.deft.bridge.tiles

import android.content.Context
import app.deft.bridge.ArgSchema
import app.deft.tiles.TileSlots
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.TilesCatalog
import app.deft.bridge.modules.TilesModule

/** The `tiles` bridge module group. */
class TilesProvider : BridgeModuleProvider {
    override val group = "tiles"

    override val catalog = TilesCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "android.tiles" to TilesModule(host),
    )

    override val argSchemas = mapOf(
        "android.tiles.request" to ArgSchema(stringMax = mapOf("label" to 30)),
        "android.tiles.update" to ArgSchema(stringMax = mapOf("label" to 30, "subtitle" to 40, "active" to 8, "open" to 8)),
        "android.tiles.release" to ArgSchema(),
    )

    // --- hand-written ---

    override fun onUninstall(context: Context, webAppId: String) = TileSlots.release(context, webAppId)
}
