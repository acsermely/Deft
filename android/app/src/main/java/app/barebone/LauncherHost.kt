package app.barebone

import app.barebone.ui.theme.applyBareboneChrome
import android.content.Context
import android.content.Intent
import app.barebone.bridge.BridgeService
import app.barebone.bridge.ConfirmChoice
import app.barebone.bridge.GrantPrompt
import app.barebone.bridge.HostLauncher
import app.barebone.bridge.HostUi
import app.barebone.catalog.Capability
import app.barebone.data.InstalledWebApp
import app.barebone.ui.consent.ConsentActivity
import app.barebone.ui.dashboard.DashboardActivity
import app.barebone.ui.special.SpecialGrantActivity

/** What the launcher gives the bridge modules (see HostRuntime, BridgeHost.install): its screens and its service. */
object LauncherHost {
    val ui = object : HostUi {
        override fun appIntent(context: Context, webAppId: String, url: String?): Intent =
            app.barebone.ui.host.WebViewHostActivity.intent(context, webAppId, url)

        override fun applyChrome(activity: android.app.Activity) =
            activity.applyBareboneChrome(BareboneApp.instance.configStore.config.value)

        override fun excludeSelf(context: Context, chooser: Intent): Intent =
            app.barebone.roles.RoleComponents.excludeSelf(context, chooser)

        override fun dashboardIntent(context: Context, tab: String?): Intent = DashboardActivity.intent(context, tab)

        override fun specialSheetIntent(
            context: Context,
            webAppId: String,
            capability: Capability,
            requestToken: String?,
            fromApp: Boolean,
            systemOnly: Boolean,
        ): Intent = SpecialGrantActivity.intent(context, webAppId, capability, requestToken, fromApp, systemOnly)

        override fun consentIntent(context: Context, app: InstalledWebApp, capabilities: List<Capability>, askToken: String): Intent? =
            ConsentActivity.pointOfUseIntent(context, app, capabilities, askToken)

        override suspend fun confirm(context: Context, app: InstalledWebApp, title: String, message: String, biometric: Boolean): ConfirmChoice =
            GrantPrompt.ask(context, app, title, message, biometric)
    }

    val launcher = object : HostLauncher {
        override fun startService(context: Context) = BridgeService.start(context)

        override fun backgroundTrigger(context: Context, webAppId: String, name: String, payloadJson: String): Boolean =
            BridgeService.backgroundTrigger(context, webAppId, name, payloadJson)

        override fun serviceIntent(context: Context): Intent = Intent(context, BridgeService::class.java)
    }
}
