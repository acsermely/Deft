package app.deft

import android.content.Context
import android.content.Intent
import app.deft.bridge.BridgeModuleProvider
import app.deft.catalog.Capability
import app.deft.flavor.FlavorFeatures
import app.deft.special.SystemAccess
import app.deft.wallpaper.DeftWallpaperService

/**
 * The launcher's own share of the provider hooks: what is still in the app while bridge modules are moved out one by one
 * (FlavorFeatures). Each module that moves takes its part with it; this shrinks to nothing.
 */
class LauncherProvider : BridgeModuleProvider {
    override val group = "launcher"

    override fun systemAccessGranted(context: Context, access: SystemAccess): Boolean? = when (access) {
        SystemAccess.WALLPAPER -> DeftWallpaperService.isCurrent(context)
        else -> FlavorFeatures.systemAccessGranted(context, access)
    }

    override fun systemAccessRequestIntent(context: Context, access: SystemAccess): Intent? = when (access) {
        SystemAccess.WALLPAPER -> Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(
                android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                DeftWallpaperService.component(context),
            )
        else -> FlavorFeatures.systemAccessRequestIntent(context, access)
    }

    override fun systemAccessComponent(context: Context, access: SystemAccess): String? = when (access) {
        SystemAccess.NOTIFICATION_LISTENER -> FlavorFeatures.notificationListenerComponent(context)
        SystemAccess.ACCESSIBILITY -> FlavorFeatures.accessibilityComponent(context)
        else -> null
    }

    override fun onSpecialGranted(context: Context, cap: Capability) = FlavorFeatures.onSpecialGranted(context, cap)
}
