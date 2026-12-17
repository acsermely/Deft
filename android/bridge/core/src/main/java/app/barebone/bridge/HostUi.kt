package app.barebone.bridge

import android.content.Context
import android.content.Intent
import app.barebone.catalog.Capability
import app.barebone.data.InstalledWebApp

/**
 * The launcher's screens that bridge modules open or point at: the dashboard, the consent and special-access sheets and
 * the per-action confirm dialog. The launcher implements it ([HostRuntime.install]); a module never names an Activity of the
 * launcher.
 */
interface HostUi {
    /** The app's own screen (its WebView host), at [url] when given. */
    fun appIntent(context: Context, webAppId: String, url: String? = null): Intent

    /** The launcher's window chrome (system bar colours from the user's theme) on a module's own sheet activity. */
    fun applyChrome(activity: android.app.Activity)

    /** [chooser] without the launcher's own role entries (browser, assistant), so a link never loops back to it. */
    fun excludeSelf(context: Context, chooser: Intent): Intent

    /** The dashboard, on [tab] when it has one by that name. */
    fun dashboardIntent(context: Context, tab: String? = null): Intent

    /** The special-access sheet for [capability]; [requestToken] ties its close to a waiting bridge call (see SpecialAsks). */
    fun specialSheetIntent(
        context: Context,
        webAppId: String,
        capability: Capability,
        requestToken: String?,
        fromApp: Boolean,
        systemOnly: Boolean,
    ): Intent

    /** The consent screen for plain [capabilities] of [app], or null when there is none to show. */
    fun consentIntent(context: Context, app: InstalledWebApp, capabilities: List<Capability>, askToken: String): Intent?

    /** Asks the user to confirm one action of [app]; the dialog names the app. */
    suspend fun confirm(context: Context, app: InstalledWebApp, title: String, message: String, biometric: Boolean): ConfirmChoice
}
