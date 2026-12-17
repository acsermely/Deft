package app.barebone.bridge

import android.app.Application
import android.content.Context
import android.content.Intent
import app.barebone.catalog.Capability
import app.barebone.special.SystemAccess
import kotlinx.serialization.json.JsonObject

/**
 * One bridge module group (a Gradle module under android/bridge/) as the launcher sees it. Each module ships one
 * implementation, `app.barebone.bridge.<module_name>.<ModuleName>Provider`; the launcher's build lists the ones its
 * dependencies contain ([BridgeModules]), so a module that is not a dependency is simply absent.
 *
 * Everything here has a default, so a provider overrides only what its group needs.
 */
interface BridgeModuleProvider {
    /** The group's name, the same as its Gradle module (`torch`, `sms`, ...). */
    val group: String

    /** The group's catalog: its capabilities with their methods and events, and the shape of each (generated, see ModuleCatalog). */
    val catalog: ModuleCatalog get() = ModuleCatalog()

    /** The bridge modules to register, each under the method prefix it serves (`torch` for `torch.set`). */
    fun modules(host: BridgeHost): List<Pair<String, BridgeModule>> = emptyList()

    // ---- process ----

    /** Application.onCreate, before the database exists. */
    fun onAppCreate(app: Application) {}

    /** The launcher's database and repository are ready (the process just started). */
    fun onAppStarted(context: Context) {}

    /** The bridge service started, or was started again (an intent): start what the group runs inside it. */
    fun onServiceStart(host: BridgeHost) {}

    /** After a reboot ([Intent.ACTION_BOOT_COMPLETED]); runs off the main thread. */
    suspend fun onBoot(context: Context) {}

    // ---- bridge calls ----

    /** Argument limits of this group's methods, merged into [BridgeArgs]'s table. */
    val argSchemas: Map<String, ArgSchema> get() = emptyMap()

    /** Methods confirmed every time, even right after a tap. */
    val alwaysConfirm: Set<String> get() = emptySet()

    /** Extra argument checks for this group's methods beyond shape and size; the message of an `invalid_args` error, or null. */
    fun validate(method: String, args: JsonObject): String? = null

    /** The text of the confirm sheet for one of this group's methods, or null. */
    fun confirmSummary(method: String, args: JsonObject): String? = null

    /** A reason to refuse [method] before it runs (for example a method only a certain page may call), or null. */
    fun methodRefusal(method: String, background: Boolean, runCapability: Capability): String? = null

    /** True to leave this successful call out of the audit log (typing, one row a minute). */
    fun skipAudit(webAppId: String, method: String, outcome: String): Boolean = false

    /** A service intent (incoming SMS, call events) addressed to the group; true when handled. */
    suspend fun handleServiceIntent(host: BridgeHost, intent: Intent): Boolean = false

    /** True when this call, with these arguments, lists enough rows that a background run must ask on screen. */
    fun bulkNeedsConfirm(method: String, args: JsonObject): Boolean = false

    /** How long background trigger [trigger] may wait to start when the group treats it as urgent, or null. */
    fun urgentMs(trigger: String): Long? = null

    /** Methods that show another app's screen (refused in a background run). */
    val uiMethods: Set<String> get() = emptySet()

    // ---- hooks between groups (a group offers, another uses; neither names the other) ----

    /** `clipboard.watchStart` from a page the group runs itself (the keyboard page): its outcome, or null when it is not its call. */
    suspend fun clipboardWatchStart(context: Context, request: BridgeRequest): BridgeOutcome? = null

    /** `clipboard.watchStop` from such a page; true when handled. */
    fun clipboardWatchStop(request: BridgeRequest): Boolean = false

    // ---- special access ----

    /** Whether Android's own switch behind [access] is on, for the accesses this group owns; null when it owns none. */
    fun systemAccessGranted(context: Context, access: SystemAccess): Boolean? = null

    /** Android's own request screen for [access] (device admin activation, default payment app, live wallpaper), or null. */
    fun systemAccessRequestIntent(context: Context, access: SystemAccess): Intent? = null

    /** The flattened component of this group's service that [access] switches on (accessibility, notification listener), or null. */
    fun systemAccessComponent(context: Context, access: SystemAccess): String? = null

    /** A special grant for [cap] was just given: start what only runs once it is on (a connected listener). */
    fun onSpecialGranted(context: Context, cap: Capability) {}

    /**
     * The launcher synced its role components; [held] are the exclusive groups that have a holder now. Runs before
     * components are switched off, while Android still knows them.
     */
    suspend fun onRoleSync(context: Context, held: Set<String>) {}

    /** A new holder took exclusive group [group] from another app: what the old holder set up must not reach it. */
    fun holderDisplaced(context: Context, group: String) {}

    // ---- lifecycle ----

    /** The launcher's home screen came to the front ([visible] true) or left it. */
    fun homeVisible(context: Context, visible: Boolean) {}

    /** The app's screen (or the agent's Preview of it) came to the front. */
    fun onScreen(webAppId: String) {}

    /** The app left the screen: stop what only runs while it is in front. */
    fun leftScreen(webAppId: String, context: Context) {}

    /**
     * The app now holds only [granted] (a revoke, a manifest change or an uninstall): stop live listeners the group
     * runs for it. Never fails the caller.
     */
    suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {}

    /** The app was uninstalled. */
    fun onUninstall(context: Context, webAppId: String) {}

    /** The last installed row of origin id [originId] was uninstalled: per-origin state (keys) goes. */
    fun onOriginGone(context: Context, originId: String) {}
}

/**
 * The bridge module groups in this build.
 *
 * The launcher's build generates `app.barebone.BridgeProviders.all` from its dependency list (app/bridge/modules.txt, see
 * app/build.gradle.kts) and installs it first thing in Application.onCreate; a module's own unit tests call [install]
 * with the providers they need. There is no lookup by name: R8 may rename or drop a class found only by reflection,
 * and a build that silently fell back to core alone would refuse every module's capability.
 */
object BridgeModules {
    @Volatile
    private var installed: List<BridgeModuleProvider>? = null

    /** Sets the provider list. Call before anything reads the catalog. */
    fun install(providers: List<BridgeModuleProvider>) {
        installed = providers
    }

    /** Fails loudly when [install] was never called: a build with no modules is a bug, not a configuration. */
    val providers: List<BridgeModuleProvider> by lazy {
        checkNotNull(installed) { "BridgeModules.install was not called before the catalog was read" }.sortedBy { it.group }
    }

    fun onAppCreate(app: Application) = providers.forEach { runCatching { it.onAppCreate(app) } }
    fun onAppStarted(context: Context) = providers.forEach { runCatching { it.onAppStarted(context) } }
    fun onServiceStart(host: BridgeHost) = providers.forEach { runCatching { it.onServiceStart(host) } }
    suspend fun onBoot(context: Context) = providers.forEach { runCatching { it.onBoot(context) } }
    fun homeVisible(context: Context, visible: Boolean) = providers.forEach { runCatching { it.homeVisible(context, visible) } }
    fun onScreen(webAppId: String) = providers.forEach { runCatching { it.onScreen(webAppId) } }
    fun leftScreen(webAppId: String, context: Context) = providers.forEach { runCatching { it.leftScreen(webAppId, context) } }
    suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) =
        providers.forEach { runCatching { it.grantsChanged(context, webAppId, granted) } }
    suspend fun clipboardWatchStart(context: Context, request: BridgeRequest): BridgeOutcome? {
        for (p in providers) p.clipboardWatchStart(context, request)?.let { return it }
        return null
    }
    fun clipboardWatchStop(request: BridgeRequest): Boolean = providers.any { it.clipboardWatchStop(request) }
    fun systemAccessGranted(context: Context, access: SystemAccess): Boolean =
        providers.firstNotNullOfOrNull { it.systemAccessGranted(context, access) } ?: false
    fun systemAccessRequestIntent(context: Context, access: SystemAccess): Intent? =
        providers.firstNotNullOfOrNull { it.systemAccessRequestIntent(context, access) }
    fun systemAccessComponent(context: Context, access: SystemAccess): String =
        providers.firstNotNullOfOrNull { it.systemAccessComponent(context, access) }.orEmpty()
    fun holderDisplaced(context: Context, group: String) =
        providers.forEach { runCatching { it.holderDisplaced(context, group) } }
    suspend fun onRoleSync(context: Context, held: Set<String>) =
        providers.forEach { runCatching { it.onRoleSync(context, held) } }
    fun onSpecialGranted(context: Context, cap: Capability) = providers.forEach { runCatching { it.onSpecialGranted(context, cap) } }
    fun onUninstall(context: Context, webAppId: String) = providers.forEach { runCatching { it.onUninstall(context, webAppId) } }
    fun onOriginGone(context: Context, originId: String) = providers.forEach { runCatching { it.onOriginGone(context, originId) } }

    /** The ids of the capabilities the modules of the build define. */
    val capabilityIds: Set<String> by lazy { providers.flatMapTo(mutableSetOf()) { it.catalog.capabilities.keys } }

    val argSchemas: Map<String, ArgSchema> by lazy { providers.flatMap { it.argSchemas.entries }.associate { it.key to it.value } }
    val alwaysConfirm: Set<String> by lazy { providers.flatMapTo(mutableSetOf()) { it.alwaysConfirm } }
    val uiMethods: Set<String> by lazy { providers.flatMapTo(mutableSetOf()) { it.uiMethods } }

    suspend fun handleServiceIntent(host: BridgeHost, intent: Intent): Boolean =
        providers.any { runCatching { it.handleServiceIntent(host, intent) }.getOrDefault(false) }
    fun bulkNeedsConfirm(method: String, args: JsonObject): Boolean = providers.any { it.bulkNeedsConfirm(method, args) }

    fun urgentMs(trigger: String): Long? = providers.firstNotNullOfOrNull { it.urgentMs(trigger) }
    fun validate(method: String, args: JsonObject): String? = providers.firstNotNullOfOrNull { it.validate(method, args) }
    fun confirmSummary(method: String, args: JsonObject): String? = providers.firstNotNullOfOrNull { it.confirmSummary(method, args) }
    fun methodRefusal(method: String, background: Boolean, runCapability: Capability): String? =
        providers.firstNotNullOfOrNull { it.methodRefusal(method, background, runCapability) }
    fun skipAudit(webAppId: String, method: String, outcome: String): Boolean = providers.any { it.skipAudit(webAppId, method, outcome) }
}
