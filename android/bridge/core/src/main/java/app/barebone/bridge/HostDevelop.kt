package app.barebone.bridge

import java.io.File

/** One workspace as `develop.list` shows it. [installed] is false for a `Documents/myapps` folder that is not imported yet. */
data class DevelopWorkspace(val slug: String, val name: String, val updatedAt: Long, val installed: Boolean)

/** One lint finding on the staged version of a workspace. */
data class DevelopFinding(
    val path: String,
    val line: Int,
    val col: Int,
    val id: String,
    val severity: String,
    val message: String,
)

/** One changed file in an apply review. [diff] is a unified diff, cut at a cap. */
data class DevelopReviewChange(val path: String, val state: String, val added: Int, val removed: Int, val diff: String)

/**
 * What the launcher's own Apply screen shows before anything touches the live app: the changes, the lint result on
 * exactly the files that will be written, and the capabilities the staged manifest declares ([newCapabilities] and
 * [removedCapabilities] are against the live manifest). Applying never grants a capability, whatever it declares.
 */
data class DevelopReview(
    val webAppId: String,
    val developerName: String,
    val slug: String,
    val appName: String,
    val changes: List<DevelopReviewChange>,
    val findings: List<DevelopFinding>,
    val declaredCapabilities: List<String>,
    val newCapabilities: List<String>,
    val removedCapabilities: List<String>,
)

/** One problem a verification or the debug ring found: [level] is `error` or `warn`; [source] the kind (console, http, load, csp, layout, smoke, ...). */
data class DevelopCheckFinding(val level: String, val source: String, val message: String, val url: String? = null, val line: Int? = null)

/** One test of `develop.verify`. */
data class DevelopTestCase(val name: String, val ok: Boolean, val message: String? = null)

/**
 * What loading the staged app off screen found. [bridge] is false when the app is not installed yet (it ran without
 * `window.barebone`). [tests] is null when the app has no `*.test.js` files.
 */
data class DevelopCheck(
    val ok: Boolean,
    val findings: List<DevelopCheckFinding>,
    val title: String,
    val text: String,
    val elements: Int,
    val bridge: Boolean,
    val tests: List<DevelopTestCase>? = null,
)

/** One entry of the per-app debug ring; [at] is epoch millis. */
data class DevelopDebugEntry(val level: String, val source: String, val message: String, val url: String?, val line: Int?, val at: Long)

/**
 * What the `develop` bridge module needs from the launcher: where the workspaces are, the rules the launcher's own
 * file tools follow (names, sizes, manifest checks), lint, the preview and the Apply screen. The launcher implements it
 * and installs it as [HostRuntime.develop]; the module never names an Activity or the agent.
 */
interface HostDevelop {
    /** The agent-made apps, and the `Documents/myapps` folders that could be imported. Off the main thread. */
    suspend fun workspaces(): List<DevelopWorkspace>

    /** The slug [raw] stands for; throws [IllegalArgumentException] with a message the page can show. */
    fun requireSlug(raw: String): String

    /** The live folder of an installed workspace, or null when there is none (never a path outside the workspaces folder). */
    fun liveDir(slug: String): File?

    /** Where staged changes are kept (private to the launcher, outside every workspace). */
    fun stagingRoot(): File

    /** True for the workspace [webAppId] itself is (an agent-made app must not rewrite its own files). */
    suspend fun isOwnWorkspace(webAppId: String, slug: String): Boolean

    /** The name of app [webAppId] for the Apply screen. */
    suspend fun appName(webAppId: String): String

    /** Creates an empty workspace (the files `apps.create` writes) and registers it without grants; returns its slug. */
    suspend fun create(slug: String): String

    /** Copies `Documents/myapps/<slug>` in as a workspace; returns its slug. Throws with a message the page can show. */
    suspend fun importShared(slug: String): String

    /** False when this build has no shared `Documents/myapps` folders at all. */
    val importAvailable: Boolean

    /** True when the launcher may read the files in `Documents/myapps` (Android's All files access). */
    fun canImport(): Boolean

    /**
     * Opens the system All files access screen for the launcher and returns [canImport] once the user comes back.
     * Only called after the module checked the tap and that the app is on screen.
     */
    suspend fun requestImportAccess(): Boolean

    /** The launcher's own rules for one file path (already confined): allowed names and depth. Throws [IllegalArgumentException]. */
    fun checkPath(normalized: String)

    /** Throws [IllegalArgumentException] when [bytes] is over the cap for file [normalized]. */
    fun checkSize(normalized: String, bytes: Long)

    /** The most files one workspace may hold. */
    val maxFiles: Int

    /** Throws [IllegalArgumentException] when [manifestJson] is not a manifest this build installs (InstallGate and the parser). */
    fun checkManifest(manifestJson: String, slug: String)

    /** The capability ids [manifestJson] declares; empty when it cannot be read. */
    fun declaredCapabilities(manifestJson: String): List<String>

    /** The display name [manifestJson] gives, or null. */
    fun manifestName(manifestJson: String): String?

    /** Lints [files] (path to text) with the profile of an app, like the launcher's own Apply. */
    suspend fun lint(files: Map<String, String>): List<DevelopFinding>

    /**
     * Shows the files in [dir] as app [slug]'s preview, over everything, with no bridge and no grants, and returns once
     * the page has loaded (true) or failed to (false). It closes on Back. [dir] is a private copy of the staged version.
     */
    suspend fun preview(webAppId: String, slug: String, dir: File): Boolean

    /** Shows the Apply screen for [review] and returns true only when the user confirmed there. */
    suspend fun confirmApply(review: DevelopReview): Boolean

    /** Called with the paths about to be overwritten or deleted, so the launcher can keep them for undo. */
    fun beforeApply(slug: String, paths: List<String>)

    /** The files of [slug] changed: refresh what the launcher derives from them (its row, triggers, the preview). */
    suspend fun afterApply(slug: String, manifestChanged: Boolean)

    /**
     * Loads the files in [dir] (a private copy of the staged version) off screen as app [slug], the way the launcher's
     * own verify does (the real origin and CSP of the installed app, a throwaway browser profile, a bridge that answers
     * from the app's existing grants and touches nothing), runs its `*.test.js` files and returns what it found.
     * Never grants anything and needs no tap.
     */
    suspend fun verify(slug: String, dir: File): DevelopCheck = throw UnsupportedOperationException("verify")

    /** The console errors, warnings and failed loads the launcher logged for app [slug] (oldest first). */
    fun debugEntries(slug: String): List<DevelopDebugEntry> = emptyList()

    /** Empties the debug ring of app [slug]. */
    fun clearDebug(slug: String) = Unit
}
