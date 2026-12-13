package app.deft.flavor

import android.app.Application
import android.content.Context
import android.content.Intent
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeErrors
import app.deft.bridge.BridgeModule
import app.deft.bridge.BridgeOutcome
import app.deft.bridge.BridgeRequest
import app.deft.bridge.BridgeService
import app.deft.bridge.modules.NfcModule
import app.deft.catalog.Capability
import app.deft.data.AppRepository
import app.deft.special.SystemAccess
import kotlinx.serialization.json.JsonObject

/**
 * The play build's side of the seam between shared code and the code only the full build has. Same API as
 * src/full/java/app/deft/flavor/FlavorFeatures.kt; here everything is a no-op, an empty table or a refusal, so the
 * play build behaves as if the full-only capabilities ([app.deft.catalog.FullOnlyCapabilities]) never existed.
 */
object FlavorFeatures {
    const val FULL = false

    // ---- process and boot ----

    fun onAppCreate(app: Application) = Unit

    fun onAppStarted(context: Context, repository: AppRepository) = Unit

    suspend fun onBoot(context: Context, repository: AppRepository) = Unit

    // ---- bridge ----

    /** From BridgeService.onCreate and onStartCommand. */
    fun onServiceStarted(service: BridgeService) = Unit

    fun registerModules(service: BridgeService, modules: MutableMap<String, BridgeModule>) = Unit

    /** Why [method] may not run from this page ([background] with [runCapability]), or null. */
    fun methodRefusal(method: String, background: Boolean, runCapability: Capability): String? = null

    /** True when a successful call should not go to the audit log this time. */
    fun skipAudit(webAppId: String, method: String, outcome: String): Boolean = false

    /** Handles a BridgeService start intent this build owns; false when it is not one. */
    suspend fun handleServiceIntent(service: BridgeService, intent: Intent): Boolean = false

    /** Starts BridgeService the way this build runs it. */
    fun startService(context: Context, intent: Intent) {
        context.startService(intent)
    }

    val argSchemas: Map<String, ArgSchema> = emptyMap()
    val alwaysConfirm: Set<String> = emptySet()

    fun confirmSummary(method: String, args: JsonObject): String? = null

    val methodCaps: List<Pair<Capability, List<String>>> = emptyList()
    val eventCaps: List<Pair<Capability, List<String>>> = emptyList()

    // ---- background runs ----

    val uiMethods: Set<String> = emptySet()

    /** A list call that would ask the user first because of its size. */
    fun bulkNeedsConfirm(method: String, args: JsonObject): Boolean = false

    fun urgentMs(trigger: String): Long? = null

    // ---- module extensions ----

    suspend fun clipboardWatchStartIme(context: Context, webAppId: String): BridgeOutcome =
        BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, "No keyboard in this build")

    fun clipboardStopIme(webAppId: String) = Unit

    /** `location.*` methods beyond watchBackground/watchStop, or null when this build has none by that name. */
    suspend fun locationMethod(context: Context, request: BridgeRequest): BridgeOutcome? = null

    fun nfcMethod(module: NfcModule, context: Context, request: BridgeRequest): BridgeOutcome? = null

    // ---- grants, roles, uninstall ----

    /** After a grant went away (or an app was removed): what this build keeps running for an exclusive holder. */
    suspend fun afterGrantsChanged(context: Context, repository: AppRepository, webAppId: String) = Unit

    fun onUninstall(context: Context, webAppId: String) = Unit

    /** After RoleComponents enabled or disabled the role components; [held] are the exclusive groups with a holder. */
    suspend fun onRoleSync(context: Context, repository: AppRepository, held: Set<String>) = Unit

    // ---- special access ----

    fun systemAccessGranted(context: Context, access: SystemAccess): Boolean = false

    fun systemAccessRequestIntent(context: Context, access: SystemAccess): Intent? = null

    fun notificationListenerComponent(context: Context): String = ""

    fun accessibilityComponent(context: Context): String = ""

    fun keyboardEnabled(context: Context): Boolean = false

    fun onSpecialGranted(context: Context, cap: Capability) = Unit

    /** True while an accessibility holder could press buttons in the notification shade. */
    suspend fun a11yWatching(): Boolean = false

    fun agentPanelShown(shown: Boolean) = Unit

    // ---- storage ----

    val sharedFolders: SharedFolders? = null

    // ---- agent ----

    /** Added to the agent's system prompt (agent/SKILL.md). */
    val agentSkillNote: String =
        "\n## This build\n\nThis is Deft from Google Play. It has no SMS, calls, call log, carrier codes, accessibility, " +
            "keyboard, notification listener, usage stats, device admin, tap to pay, reading all media, or location all " +
            "the time (geofences). An app that declares one of those capabilities cannot be installed or applied here. If " +
            "a request needs one, say that it needs Deft Full, from ${app.deft.registry.InstallGate.DOWNLOAD_URL}, and offer what this build can do " +
            "instead (for photos, `files.pickMedia`; for a route with the screen off, `location.watchBackground` in an " +
            "`fgs.start` location session).\n"
}
