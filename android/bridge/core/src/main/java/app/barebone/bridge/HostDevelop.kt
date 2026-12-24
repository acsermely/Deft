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

/**
 * What the `develop` bridge module needs from the launcher: where the workspaces are, the rules the launcher's own
 * file tools follow (names, sizes, manifest checks), lint and the Apply screen. The launcher implements it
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

    /** The id of the installed app that is workspace [slug], or null when none is installed. Only agent-made apps have one. */
    suspend fun appIdOf(slug: String): String?

    /** The name of app [webAppId] for the Apply screen. */
    suspend fun appName(webAppId: String): String

    /** Creates an empty workspace (the files `apps.create` writes) and registers it without grants; returns its slug. */
    suspend fun create(slug: String): String

    /** Opens the live app [slug] as a tap on it on the home screen does (its consent screen first when it has asks). Back from it returns to [from], the web app that asked. Suspends until it opened (true) or the user cancelled its consent screen (false). */
    suspend fun openApp(slug: String, from: String): Boolean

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

    /** Lints [files] (path to text) with the profile of an app, for the Apply screen. */
    suspend fun lint(files: Map<String, String>): List<DevelopFinding>

    /** Shows the Apply screen for [review] (a change that adds a capability) and returns true only when the user confirmed there. */
    suspend fun confirmApply(review: DevelopReview): Boolean

    /** The files of [slug] changed: refresh what the launcher derives from them (its row, triggers, the preview). */
    suspend fun afterApply(slug: String, manifestChanged: Boolean)
}
