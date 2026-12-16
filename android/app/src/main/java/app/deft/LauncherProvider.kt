package app.deft

import android.content.Context
import android.content.Intent
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.LauncherArgs
import app.deft.webview.PickedMedia
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import app.deft.bridge.BridgeOutcome
import app.deft.bridge.BridgeRequest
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

    override val argSchemas = LauncherArgs.schemas

    override val alwaysConfirm = LauncherArgs.alwaysConfirm

    override fun confirmSummary(method: String, args: JsonObject): String? = LauncherArgs.confirmSummary(method, args)

    // Picked files are served back on the app's origin, so only media types may be asked for (see PickedMedia).
    override fun validate(method: String, args: JsonObject): String? {
        if (method != "files.pickMedia") return null
        val mime = (args["mime"] as? JsonPrimitive)?.contentOrNull
        if (args["mime"] != null && (mime == null || !PickedMedia.isPickMime(mime))) {
            return "mime must be image/*, video/*, audio/* or a type under them, such as image/png"
        }
        return null
    }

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

    override suspend fun clipboardWatchStart(context: Context, request: BridgeRequest): BridgeOutcome? =
        if (request.runCapability == Capability.IME) FlavorFeatures.clipboardWatchStartIme(context, request.webAppId) else null

    override fun clipboardWatchStop(request: BridgeRequest): Boolean {
        if (request.runCapability != Capability.IME) return false
        FlavorFeatures.clipboardStopIme(request.webAppId)
        return true
    }

    override fun urgentMs(trigger: String): Long? = FlavorFeatures.urgentMs(trigger)

    override fun onSpecialGranted(context: Context, cap: Capability) = FlavorFeatures.onSpecialGranted(context, cap)

    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        // The keyboard page's clipboard listener is main-thread only.
        if (Capability.CLIPBOARD_WATCH !in granted) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { FlavorFeatures.clipboardStopIme(webAppId) }
        }
    }
}
