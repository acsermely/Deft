package app.barebone.webview

import android.content.Context
import android.webkit.PermissionRequest
import app.barebone.BareboneApp
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.OsPermissions
import app.barebone.bridge.RuntimePermissions
import app.barebone.bridge.SpecialAsk
import app.barebone.catalog.Capability
import app.barebone.data.AppRepository
import app.barebone.data.InstalledWebApp

/**
 * Camera and microphone for a web page (WebView `onPermissionRequest`): the launcher grant plus Android's permission.
 * Shared by the app host and the develop Preview, so a previewed app gets the same answer as the real one.
 */
object WebMediaGrants {
    /**
     * The resources of one web request that may be granted: the launcher grant and, for camera or microphone,
     * Android's permission (one combined ask, on screen after a tap). Empty when any resource is refused.
     */
    suspend fun grants(context: Context, request: PermissionRequest, installed: InstalledWebApp): Array<String> {
        val repo = BareboneApp.instance.repository
        val plain = mutableListOf<Pair<String, Capability>>()
        for (r in request.resources) {
            val cap = WebPlatform.capabilityFor(r)
            if (cap == null) {
                repo.log(installed.id, "webview", "media", r, "ignored")
                continue
            }
            plain += r to cap
        }
        // One consent screen for every never-asked capability of this request (camera and microphone together).
        // A denied or refused one refuses the whole request.
        if (!launcherGrantsOk(context, repo, installed, plain.map { it.second }.distinct())) {
            plain.forEach { (r, cap) -> repo.log(installed.id, "webview", cap.id, r, "denied") }
            return emptyArray()
        }
        val ok = plain.map { it.first }.toMutableList()
        val osNeeded = ok.mapNotNull { WebPlatform.osPermissionFor(it) }
        if (osNeeded.isNotEmpty()) {
            val perms = osNeeded.map { it.first }.distinct()
            val message = "Allow ${RuntimePermissions.friendlyNames(perms)} for Barebone"
            if (OsPermissions.ensure(context, installed.id, false, perms, message) != null) {
                ok.forEach { repo.log(installed.id, "webview", WebPlatform.capabilityFor(it)?.id ?: "media", it, "os-denied") }
                return emptyArray()
            }
        }
        ok.forEach { repo.log(installed.id, "webview", WebPlatform.capabilityFor(it)?.id ?: "media", it, "ok") }
        return ok.toTypedArray()
    }

    /**
     * The launcher grants for plain capabilities. Never-asked ones (no row) open one point-of-use consent screen with
     * the same gates as a bridge call; an explicit denial and any special capability stay a plain refusal.
     */
    suspend fun launcherGrantsOk(context: Context, repo: AppRepository, installed: InstalledWebApp, caps: List<Capability>): Boolean {
        if (caps.isEmpty()) return true
        return SpecialAsk.ensureConsent(
            context, repo, installed.id, caps, background = false,
            code = BridgeErrors.NOT_GRANTED, message = "${caps.joinToString { it.id }} is revoked",
        ) !is SpecialAsk.Outcome.Refused
    }
}
