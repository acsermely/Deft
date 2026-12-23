package app.barebone.bridge.tiles

import android.content.Context
import app.barebone.bridge.ArgSchema
import app.barebone.catalog.Capability
import app.barebone.tiles.TileSlots
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.TilesCatalog
import app.barebone.bridge.modules.TilesModule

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

    // There are only a few tiles for all apps, so one that may not use its tile gives it back.
    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (Capability.TILES !in granted) TileSlots.release(context, webAppId)
    }

    override fun onUninstall(context: Context, webAppId: String) = TileSlots.release(context, webAppId)
}
