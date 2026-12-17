package app.barebone.bridge.a11y

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import app.barebone.a11y.A11yGuard
import app.barebone.a11y.A11yHooks
import app.barebone.a11y.BareboneAccessibilityService
import app.barebone.bridge.A11ySpec
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.A11yCatalog
import app.barebone.bridge.modules.A11yModule
import app.barebone.catalog.Capability
import app.barebone.special.SystemAccess

/** The `a11y` bridge module group. */
class A11yProvider : BridgeModuleProvider {
    override val group = "a11y"

    override val catalog = A11yCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "android.a11y" to A11yModule(host),
    )

    // --- hand-written ---
    // Numbers are short; setText at most A11ySpec.SET_TEXT_MAX; a path has at most 50 points.
    override val argSchemas = mapOf(
        "android.a11y.windowTree" to ArgSchema(stringMax = mapOf("maxDepth" to 8, "maxNodes" to 8)),
        "android.a11y.perform" to ArgSchema(
            stringMax = mapOf("nodeId" to A11ySpec.NODE_ID_MAX, "action" to 32, "text" to A11ySpec.SET_TEXT_MAX),
        ),
        "android.a11y.gesture" to ArgSchema(
            stringMax = mapOf("durationMs" to 8),
            arrayMax = mapOf("path" to A11ySpec.MAX_POINTS),
        ),
        "android.a11y.global" to ArgSchema(stringMax = mapOf("action" to 32)),
    )

    /** Lets the accessibility service know when a grant or confirm screen shows, and the launcher whether it runs. */
    override fun onAppCreate(app: Application) {
        A11yGuard.install(app)
        A11yHooks.serviceRunning = { BareboneAccessibilityService.instance != null }
    }

    // The launcher's own service component, not just any service of this package.
    override fun systemAccessGranted(context: Context, access: SystemAccess): Boolean? =
        if (access != SystemAccess.ACCESSIBILITY) null
        else A11ySpec.enabledIn(
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            context.packageName,
            BareboneAccessibilityService::class.java.name,
        )

    override fun systemAccessComponent(context: Context, access: SystemAccess): String? =
        if (access == SystemAccess.ACCESSIBILITY) ComponentName(context, BareboneAccessibilityService::class.java).flattenToString()
        else null

    /** A connected accessibility service starts forwarding and shows "in use" now. */
    override fun onSpecialGranted(context: Context, cap: Capability) {
        if (cap == Capability.ACCESSIBILITY) BareboneAccessibilityService.syncUse(context)
    }
}
