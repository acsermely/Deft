package app.barebone.webview

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import app.barebone.BareboneApp
import app.barebone.catalog.Capability
import app.barebone.data.AppRepository
import app.barebone.roles.RoleSpec
import app.barebone.share.InboxDelivery
import app.barebone.ui.host.WebViewHostActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Checked on an SM-A165F through the BrowserView alias (adb am start, Barebone not the default browser): a link inside
// an installed site's scope opens that site's app at the link's own path, cold and with the app already open.
// DEVICE-UNCHECKED (link-routing): with Barebone as the default browser, tap a link in another app and check: a host the
// user turned on for a native app (its Open by default screen) opens that app; anything else, a host an app merely
// claims included, opens Chrome (Custom Tab by default, full browser with
// open_in = "browser") and never loops back. Sign-in flows that hop to another origin (OAuth) leave the app's WebView
// for the browser.
/**
 * The Android half of [LinkRouter]: looks up the link's handlers and the browsers, then opens the route. Used for
 * links Barebone receives as the default browser and for out-of-scope navigations inside an app's WebView.
 */
object LinkRouting {
    private const val TAG = "LinkRouting"

    /** A host nobody registers; whatever opens it is a browser. */
    private const val PROBE_URL = "https://barebone-link-probe.invalid/"

    /** Routes [url] and opens it. [fromAppId] is the app the navigation comes from (null for an outside link). */
    suspend fun open(context: Context, url: String, fromAppId: String? = null) {
        if (!RoleSpec.validBrowserUrl(url)) return
        // An install link opens the install sheet (which asks before anything is stored), whatever else claims it.
        // One tapped inside an app (the Store) leaves the user in that app, as an app store does; an outside link
        // opens the app it installed.
        if (app.barebone.workspace.InstallLink.isInstallLink(url)) {
            val install = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .setClass(context, app.barebone.ui.install.InstallActivity::class.java)
                .putExtra(app.barebone.ui.install.InstallActivity.EXTRA_STAY, fromAppId != null)
            if (context !is android.app.Activity) install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(install) }.onFailure { Log.w(TAG, "install sheet not opened", it) }
            return
        }
        val repo = BareboneApp.instance.repository
        val route = withContext(Dispatchers.IO) { decide(context, repo, url, fromAppId) }
        Log.i(TAG, "route ${route.javaClass.simpleName}")
        launch(context, url, route)
    }

    suspend fun decide(context: Context, repo: AppRepository, url: String, fromAppId: String?): LinkRouter.Route {
        val handlers = handlersFor(context, url)
        val browsers = handlersFor(context, PROBE_URL).map { it.packageName }.toSet()
        val apps = repo.scopedApps()
        val holder = Capability.ROLE_BROWSER.exclusiveGroup?.let { repo.specialHolder(it) }
        val links = BareboneApp.instance.configStore.config.value.links
        return LinkRouter.route(
            url = url,
            handlers = handlers,
            browsers = browsers,
            selfPackage = context.packageName,
            apps = apps,
            currentAppId = fromAppId,
            roleHolder = holder,
            fallbackSetting = links.fallbackBrowser,
            customTab = links.customTab,
        )
    }

    /** The browser [LinkRouter.Route.Browser] would use: never Barebone itself. Null when none is installed. */
    fun fallbackBrowser(context: Context): String? {
        val browsers = handlersFor(context, PROBE_URL).map { it.packageName }.toSet()
        val setting = BareboneApp.instance.configStore.config.value.links.fallbackBrowser
        return LinkRouter.pickBrowser(setting, browsers, context.packageName)
    }

    private fun handlersFor(context: Context, url: String): List<LinkRouter.Handler> {
        val pm = context.packageManager
        val uri = Uri.parse(url)
        val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        val flags = PackageManager.MATCH_ALL or PackageManager.GET_RESOLVED_FILTER
        val found = runCatching { pm.queryIntentActivities(intent, flags) }.getOrDefault(emptyList())
        return found.mapNotNull { ri ->
            val info = ri.activityInfo ?: return@mapNotNull null
            LinkRouter.Handler(
                packageName = info.packageName,
                activityName = info.name,
                // An app that names hosts in its filter claims those sites; a browser names none.
                declaresHost = (ri.filter?.countDataAuthorities() ?: 0) > 0 &&
                    approved(context, info.packageName, uri.host.orEmpty()),
            )
        }
    }

    /**
     * Whether Android lets [packageName] open links to [host]: verified, or turned on by the user. Android 11 has no
     * way to ask, so there a host in the app's filter is enough.
     */
    private fun approved(context: Context, packageName: String, host: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val state = runCatching {
            context.getSystemService(DomainVerificationManager::class.java).getDomainVerificationUserState(packageName)
        }.getOrNull() ?: return false
        if (!state.isLinkHandlingAllowed) return false
        val hosts = state.hostToStateMap.filterValues { it != DomainVerificationUserState.DOMAIN_STATE_NONE }.keys
        return LinkRouter.coversHost(hosts, host)
    }

    private suspend fun launch(context: Context, url: String, route: LinkRouter.Route) {
        val uri = Uri.parse(url)
        // A trampoline that is the root of its own task (RoleEntryActivity started with NEW_TASK, as a Custom Tab
        // launched from the home screen is) sits in a task hidden from Recents: what it opens there is lost when the
        // user switches apps, so it gets a task of its own.
        // DEVICE-UNCHECKED (link-new-task): from the home screen, open a link that goes to Chrome, switch to another
        // app and back through Recents: the page is still there.
        val newTask = context !is android.app.Activity || context.isTaskRoot
        fun Intent.task(): Intent = if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else this
        try {
            when (route) {
                is LinkRouter.Route.Native -> context.startActivity(
                    Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
                        .setClassName(route.packageName, route.activityName).task(),
                )
                is LinkRouter.Route.App -> context.startActivity(WebViewHostActivity.intent(context, route.appId, url))
                is LinkRouter.Route.RoleHolder -> {
                    val repo = BareboneApp.instance.repository
                    withContext(Dispatchers.IO) {
                        // The link itself is not logged (user content); the row keeps the grant from looking unused.
                        repo.log(route.appId, "inbound", Capability.ROLE_BROWSER.id, "share.viewReceived", "ok")
                    }
                    InboxDelivery.emit(route.appId, "share.viewReceived", RoleSpec.browserPayload(url))
                    context.startActivity(WebViewHostActivity.intent(context, route.appId))
                }
                is LinkRouter.Route.Browser -> openBrowser(context, uri, route, newTask)
                LinkRouter.Route.Nowhere ->
                    Toast.makeText(context, "No browser is installed to open this link.", Toast.LENGTH_SHORT).show()
            }
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "route target missing", e)
            Toast.makeText(context, "This link can't be opened.", Toast.LENGTH_SHORT).show()
        } catch (e: SecurityException) {
            Log.w(TAG, "route target refused", e)
            Toast.makeText(context, "This link can't be opened.", Toast.LENGTH_SHORT).show()
        }
    }

    /** The package is set explicitly, so the link never resolves back to Barebone (the default browser). */
    private fun openBrowser(context: Context, uri: Uri, route: LinkRouter.Route.Browser, newTask: Boolean) {
        if (route.customTab) {
            val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
            tab.intent.setPackage(route.packageName)
            if (newTask) tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            tab.launchUrl(context, uri)
            return
        }
        val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(route.packageName)
        if (newTask) view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(view)
    }
}
