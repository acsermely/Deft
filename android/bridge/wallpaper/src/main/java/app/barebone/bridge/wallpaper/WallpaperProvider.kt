package app.barebone.bridge.wallpaper

import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.WallpaperCatalog

/** The `wallpaper` bridge module group. */
class WallpaperProvider : BridgeModuleProvider {
    override val group = "wallpaper"

    override val catalog = WallpaperCatalog.catalog
}
