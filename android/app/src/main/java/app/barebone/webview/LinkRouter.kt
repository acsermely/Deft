package app.barebone.webview

import app.barebone.registry.WebScope

/**
 * Where an http(s) link goes, in this order:
 * 1. a native app that names the link's host and that Android approved for it: verified, or turned on by the user
 *    (not a browser, not the launcher). A name in an app's filter alone proves nothing, any app can claim any site,
 * 2. the installed Barebone app whose `scope` contains the link (the most specific scope wins),
 * 3. the web app holding `android.role.browser`, else the fallback browser, by explicit package so the link never
 *    comes back to the launcher.
 * Verified App Links never get here: Android routes them to their app first. Pure; the Android lookups are
 * done by [LinkRouting] and passed in.
 */
object LinkRouter {
    /** One `ACTION_VIEW` handler of the link, from `queryIntentActivities`; [declaresHost] only when approved too. */
    data class Handler(val packageName: String, val activityName: String, val declaresHost: Boolean)

    data class ScopedApp(val id: String, val scope: String)

    sealed interface Route {
        data class Native(val packageName: String, val activityName: String) : Route
        data class App(val appId: String) : Route
        data class RoleHolder(val appId: String) : Route
        data class Browser(val packageName: String, val customTab: Boolean) : Route

        /** No browser at all; the caller tells the user. */
        data object Nowhere : Route
    }

    const val CHROME = "com.android.chrome"

    /**
     * [handlers] are the link's handlers, [browsers] the packages that open any web link (they answer a probe URL
     * on a host nobody claims). [currentAppId] is the app the link comes from, never routed back to itself.
     */
    fun route(
        url: String,
        handlers: List<Handler>,
        browsers: Set<String>,
        selfPackage: String,
        apps: List<ScopedApp>,
        currentAppId: String?,
        roleHolder: String?,
        fallbackSetting: String,
        customTab: Boolean,
    ): Route {
        nativeHandler(handlers, browsers, selfPackage)?.let { return Route.Native(it.packageName, it.activityName) }
        appFor(url, apps, currentAppId)?.let { return Route.App(it) }
        if (roleHolder != null && roleHolder != currentAppId) return Route.RoleHolder(roleHolder)
        val browser = pickBrowser(fallbackSetting, browsers, selfPackage) ?: return Route.Nowhere
        return Route.Browser(browser, customTab)
    }

    /**
     * Whether a navigation inside a website's WebView stays there: inside its [scope], or anywhere on its own
     * [origin] (sign-in and settings pages a narrow scope leaves out). Everything else is routed with [route].
     */
    fun staysInApp(url: String, origin: String, scope: String?): Boolean {
        val own = WebScope.origin(origin) ?: return false
        if (scope != null && WebScope.inScope(url, scope)) return true
        return WebScope.origin(url) == own
    }

    /** Whether [hosts], the ones an app is approved for (`example.com`, or `*.example.com` for subdomains), cover [host]. */
    fun coversHost(hosts: Set<String>, host: String): Boolean {
        val name = host.lowercase()
        return hosts.any { h ->
            val approved = h.lowercase()
            if (approved.startsWith("*.")) name.endsWith(approved.drop(1)) else name == approved
        }
    }

    /** The first handler that is not a browser, not the launcher, and names the host in its filter. */
    fun nativeHandler(handlers: List<Handler>, browsers: Set<String>, selfPackage: String): Handler? =
        handlers.firstOrNull { it.declaresHost && it.packageName != selfPackage && it.packageName !in browsers }

    /** The installed app whose scope contains [url], longest scope first; [exclude] is never picked. */
    fun appFor(url: String, apps: List<ScopedApp>, exclude: String? = null): String? =
        apps.filter { it.id != exclude && WebScope.inScope(url, it.scope) }
            .maxByOrNull { WebScope.path(it.scope)?.length ?: 0 }
            ?.id

    /**
     * The fallback browser: the setting when that package is an installed browser, else Chrome when installed,
     * else the first other browser by name. Never the launcher.
     */
    fun pickBrowser(setting: String, browsers: Set<String>, selfPackage: String): String? {
        val others = browsers.filter { it != selfPackage }
        val wanted = setting.trim()
        if (wanted.isNotEmpty() && wanted in others) return wanted
        if (CHROME in others) return CHROME
        return others.sorted().firstOrNull()
    }
}
