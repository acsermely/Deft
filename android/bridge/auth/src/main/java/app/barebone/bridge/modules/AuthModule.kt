package app.barebone.bridge.modules

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import app.barebone.bridge.AuthLoopback
import app.barebone.bridge.AuthNonces
import app.barebone.bridge.AuthSpec
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgePicks
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.HostRuntime
import app.barebone.bridge.HostSurfaces
import app.barebone.bridge.UserGesture
import app.barebone.bridge.jsonArg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

// DEVICE-UNCHECKED (auth session (Custom Tab + redirect)): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: an OAuth login against a test IdP completes.
// Remove this note once checked.
/**
 * `auth.prepare` / `auth.start`: OAuth sign-in in a Custom Tab. The app asks for a
 * nonce, builds its sign-in URL with the redirect `<scheme>:/cb/<nonce>`, then calls `auth.start`
 * while on screen. The redirect comes back through [app.barebone.ui.auth.AuthRedirectActivity].
 * With `redirect: "loopback"` the redirect is `http://localhost:<port>/cb/<nonce>` on a one-shot
 * listener ([AuthLoopback]) for providers that refuse custom schemes.
 */
class AuthModule(private val context: Context) : BridgeModule {
    override suspend fun invoke(request: BridgeRequest): BridgeOutcome = when (request.method) {
        "auth.prepare" -> prepare(request)
        "auth.start" -> start(request)
        else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
    }

    private suspend fun prepare(request: BridgeRequest): BridgeOutcome {
        val mode = jsonArg(request.args, "redirect") ?: "scheme"
        if (mode != "scheme" && mode != "loopback") {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "redirect must be \"scheme\" or \"loopback\"")
        }
        val nonce = AuthNonces.shared.issue(request.webAppId)
        // The oldest unfinished sign-in may just have been dropped for this one; its listener goes too.
        loopbacks.keys.filterNot { AuthNonces.shared.known(it) }.forEach { loopbacks.remove(it)?.close() }
        val redirect = if (mode == "loopback") {
            val name = runCatching { HostRuntime.repository.getApp(request.webAppId)?.name }.getOrNull() ?: "the app"
            val listener = try {
                AuthLoopback.open(nonce, name)
            } catch (e: Exception) {
                AuthNonces.shared.cancel(nonce)
                return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "Could not open the local sign-in listener")
            }
            loopbacks[nonce] = listener
            // Never started, never finished: close it when the nonce expires.
            watchScope.launch {
                delay(AuthNonces.TTL_MS)
                loopbacks.remove(nonce)?.close()
            }
            AuthLoopback.redirectUri(listener.port, nonce)
        } else {
            AuthSpec.redirectUri(AuthSpec.scheme(context.packageName), nonce)
        }
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("nonce", JsonPrimitive(nonce))
                put("redirectUri", JsonPrimitive(redirect))
            },
        )
    }

    private suspend fun start(request: BridgeRequest): BridgeOutcome {
        val url = jsonArg(request.args, "url")
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "url required")
        val nonce = jsonArg(request.args, "nonce")
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "nonce required")
        AuthSpec.startUrlProblem(url)?.let { return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, it) }
        if (!AuthSpec.isNonce(nonce)) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "nonce is not valid")
        HostSurfaces.forRequest(request)
            ?: return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, BridgeErrors.NOT_ON_SCREEN)
        if (!UserGesture.recent(request.webAppId)) {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "Sign-in needs a tap in the app first")
        }
        if (!AuthNonces.shared.start(nonce, request.webAppId)) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "Sign-in was not prepared, or it already ran or expired")
        }
        // Registered before the tab opens, so a fast redirect is not lost.
        val result = BridgePicks.registerAuth(nonce)
        val loopback = loopbacks.remove(nonce)
        loopback?.serve { target ->
            // Same rule as the scheme redirect: only the started sign-in of the app that prepared it completes.
            val owner = AuthNonces.shared.complete(nonce) ?: return@serve
            BridgePicks.completeAuth(nonce, "http://localhost:${loopback.port}$target")
            // DEVICE-UNCHECKED (auth loopback): started from the service, not from an activity; Android may
            // refuse the background start. Check that the app comes back in front of the browser.
            runCatching {
                context.startActivity(
                    HostRuntime.ui.appIntent(context, owner)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            }
        }
        try {
            val opened = withContext(Dispatchers.Main) { openTab(url) }
            if (!opened) return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "No browser can open the sign-in page")
            val redirect = withTimeoutOrNull(AuthNonces.TTL_MS) { result.await() }
                ?: return BridgeOutcome.Err(BridgeErrors.CANCELLED, "Sign-in was closed or timed out")
            return BridgeOutcome.Ok(buildJsonObject { put("url", JsonPrimitive(redirect)) })
        } finally {
            loopback?.close()
            AuthNonces.shared.cancel(nonce)
            BridgePicks.completeAuth(nonce, null)
        }
    }

    private fun openTab(url: String): Boolean = try {
        val uri = Uri.parse(url)
        // Never the launcher itself: while it holds the browser role, an unpinned Custom Tab would
        // open in the role alias and hand app A's sign-in page to the browser holder.
        val browser = browserPackage(uri)
        if (browser == null) {
            false
        } else {
            val intent: Intent = CustomTabsIntent.Builder().setShowTitle(true).build().intent
            intent.setData(uri)
            intent.setPackage(browser)
            // Started from the service, not an activity, so the tab needs its own task.
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }
    } catch (_: ActivityNotFoundException) {
        false
    }

    private fun browserPackage(uri: Uri): String? = runCatching {
        val pm = context.packageManager
        val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        val default = pm.resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val all = pm.queryIntentActivities(view, PackageManager.MATCH_ALL).map { it.activityInfo.packageName }
        val tabs = (listOfNotNull(default) + all).distinct().filter { pkg ->
            pm.resolveService(Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION).setPackage(pkg), 0) != null
        }.toSet()
        pickBrowser(default, all, tabs, context.packageName)
    }.getOrNull()

    companion object {
        /** Loopback listeners opened by `auth.prepare` and not yet claimed by `auth.start`, by nonce. */
        private val loopbacks = java.util.concurrent.ConcurrentHashMap<String, AuthLoopback.Listener>()

        /**
         * The browser a sign-in tab is pinned to: the default browser if it is a real one, else the
         * first browser with Custom Tabs, else any browser. Never [own] (the launcher's browser-role
         * alias) and never `android` (the "choose an app" screen when no default is set).
         */
        fun pickBrowser(default: String?, all: List<String>, customTabs: Set<String>, own: String): String? {
            val real = (listOfNotNull(default) + all).distinct().filter { it != own && it != "android" }
            return real.firstOrNull { it == default && it in customTabs }
                ?: real.firstOrNull { it in customTabs }
                ?: real.firstOrNull()
        }

        private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Gives a sign-in page this long to finish before the user's return counts as closing it. */
        private const val RETURN_GRACE_MS = 1_500L

        /**
         * Called when the launcher's own screen resumes. A redirect ends the sign-in in its own
         * activity and never resumes this one, so a resume while a sign-in is open means the user
         * came back without finishing it (closed the tab). Those sign-ins end as cancelled, after a
         * short grace so a redirect that is still being handed over is not lost. Only sign-ins of
         * [webAppId] that were started before this call are affected; other apps are not touched.
         */
        fun hostResumed(webAppId: String) {
            val open = AuthNonces.shared.startedNonces(webAppId)
            if (open.isEmpty()) return
            watchScope.launch {
                delay(RETURN_GRACE_MS)
                for (nonce in open) {
                    if (AuthNonces.shared.abandon(nonce)) BridgePicks.completeAuth(nonce, null)
                }
            }
        }
    }
}
