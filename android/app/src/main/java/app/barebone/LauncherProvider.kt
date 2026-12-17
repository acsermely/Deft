package app.barebone

import android.content.Context
import android.content.Intent
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.LauncherArgs
import app.barebone.webview.PickedMedia
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.catalog.Capability
import app.barebone.flavor.FlavorFeatures
import app.barebone.special.SystemAccess
import app.barebone.wallpaper.BareboneWallpaperService

/**
 * The launcher's own share of the provider hooks: what is still in the app while bridge modules are moved out one by one
 * (FlavorFeatures). Each module that moves takes its part with it; this shrinks to nothing.
 */
class LauncherProvider : BridgeModuleProvider {
    override val group = "launcher"

    override val argSchemas = LauncherArgs.schemas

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
        SystemAccess.WALLPAPER -> BareboneWallpaperService.isCurrent(context)
        else -> FlavorFeatures.systemAccessGranted(context, access)
    }

    override fun systemAccessRequestIntent(context: Context, access: SystemAccess): Intent? = when (access) {
        SystemAccess.WALLPAPER -> Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(
                android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                BareboneWallpaperService.component(context),
            )
        else -> null
    }

    override fun systemAccessComponent(context: Context, access: SystemAccess): String? = when (access) {
        else -> null
    }

    override suspend fun clipboardWatchStart(context: Context, request: BridgeRequest): BridgeOutcome? =
        if (request.runCapability == Capability.IME) FlavorFeatures.clipboardWatchStartIme(context, request.webAppId) else null

    override fun clipboardWatchStop(request: BridgeRequest): Boolean {
        if (request.runCapability != Capability.IME) return false
        FlavorFeatures.clipboardStopIme(request.webAppId)
        return true
    }

    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        // The keyboard page's clipboard listener is main-thread only.
        if (Capability.CLIPBOARD_WATCH !in granted) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { FlavorFeatures.clipboardStopIme(webAppId) }
        }
    }

    /**
     * `android.ime.*` only from the keyboard page the launcher's keyboard shows, never from the app's own pages, its
     * background runs or its wallpaper page.
     */
    override fun methodRefusal(method: String, background: Boolean, runCapability: Capability): String? =
        if (app.barebone.ime.ImeSpec.methodAllowed(method, background && runCapability == Capability.IME)) null
        else "Only the app's keyboard page can do this"

    /** When a typing call of each app was last written to the audit log. */
    private val imeTypingLogged = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Typing is one call per key; successful key calls are logged at most once a minute per app, so the audit
     * log does not become a record of when each key was pressed.
     */
    override fun skipAudit(webAppId: String, method: String, outcome: String): Boolean {
        if (outcome != "ok" || method !in app.barebone.ime.ImeSpec.TYPING_METHODS) return false
        val now = System.currentTimeMillis()
        if (!app.barebone.ime.ImeSpec.shouldLogTyping(imeTypingLogged[webAppId], now)) return true
        imeTypingLogged[webAppId] = now
        return false
    }
}
