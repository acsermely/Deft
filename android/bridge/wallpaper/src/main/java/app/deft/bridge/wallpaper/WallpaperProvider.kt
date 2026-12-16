package app.deft.bridge.wallpaper

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.WallpaperCatalog

/** The `wallpaper` bridge module group. */
class WallpaperProvider : BridgeModuleProvider {
    override val group = "wallpaper"

    override val catalog = WallpaperCatalog.catalog
}
