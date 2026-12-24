package app.barebone.ui.develop

import android.content.Context
import android.content.Intent
import app.barebone.BareboneApp
import app.barebone.bridge.DevelopFinding
import app.barebone.bridge.DevelopReview
import app.barebone.bridge.DevelopLogs
import app.barebone.bridge.DevelopWorkspace
import app.barebone.bridge.HostDevelop
import app.barebone.flavor.FlavorFeatures
import app.barebone.registry.BareboneManifestParser
import app.barebone.registry.InstallGate
import app.barebone.ui.workspace.WorkspaceLaunchActivity
import app.barebone.webview.BareboneLintEngine
import app.barebone.webview.BareboneLintFormat
import app.barebone.workspace.BarebonePaths
import app.barebone.workspace.MyAppsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.util.UUID

/**
 * The launcher's side of the `develop` bridge module ([HostDevelop]): the same workspace rules, lint, history and
 * registration the launcher itself uses, with the Apply screen in this package. The files of an app a
 * web page stages live in `filesDir/barebone/staging`, outside every workspace.
 */
class LauncherDevelop(private val context: Context) : HostDevelop {
    private val app get() = BareboneApp.instance
    private val myApps get() = app.myApps

    override suspend fun workspaces(): List<DevelopWorkspace> = withContext(Dispatchers.IO) {
        val local = myApps.listProjects().map { DevelopWorkspace(it.slug, it.name, updatedAt(it.dir), true) }
        val folders = FlavorFeatures.sharedFolders
        val shared = if (folders == null) {
            emptyList()
        } else {
            val root = runCatching { folders.root() }.getOrNull()
            runCatching { folders.list(context) }.getOrDefault(emptyList()).map {
                DevelopWorkspace(it.slug, it.name, root?.let { r -> File(r, it.slug).lastModified() } ?: 0L, false)
            }
        }
        local + shared.filter { s -> local.none { it.slug == s.slug } }
    }

    private fun updatedAt(dir: File): Long {
        var latest = dir.lastModified()
        var n = 0
        dir.walkTopDown().onEnter { true }.forEach { f ->
            if (++n > 2_000) return latest
            if (f.isFile) latest = maxOf(latest, f.lastModified())
        }
        return latest
    }

    override fun requireSlug(raw: String): String = MyAppsStore.requireSlug(raw)

    override fun liveDir(slug: String): File? = runCatching {
        if (myApps.hasProject(slug)) myApps.projectDir(slug) else null
    }.getOrNull()

    override fun stagingRoot(): File = File(context.filesDir, "barebone/staging")

    override suspend fun isOwnWorkspace(webAppId: String, slug: String): Boolean =
        app.repository.getApp(webAppId)?.workspaceSlug == slug

    override suspend fun appIdOf(slug: String): String? = app.repository.bySlug(slug)?.id

    override suspend fun appName(webAppId: String): String = app.repository.getApp(webAppId)?.name ?: webAppId

    override suspend fun create(slug: String): String = withContext(Dispatchers.IO) {
        val created = myApps.create(slug)
        runCatching { app.repository.ensureWorkspaceApp(created.slug) }
        created.slug
    }

    override suspend fun openApp(slug: String, from: String): Boolean {
        val done = OpenerReturn.expect(from)
        try {
            context.startActivity(WorkspaceLaunchActivity.intent(context, slug, returnTo = from).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return done.await()
        } finally {
            OpenerReturn.forget(from, done)
        }
    }

    override suspend fun importShared(slug: String): String = withContext(Dispatchers.IO) {
        val folders = FlavorFeatures.sharedFolders ?: throw IllegalStateException("Phone folders are not available in this build")
        folders.import(context, slug).also { runCatching { app.repository.ensureWorkspaceApp(it) } }
    }

    override val importAvailable: Boolean get() = FlavorFeatures.sharedFolders != null

    override fun canImport(): Boolean = FlavorFeatures.sharedFolders?.canRead() == true

    // DEVICE-UNCHECKED (develop): the All files access screen opens from a transparent trampoline activity and this
    // resolves when the user comes back. Check on a phone: tap "Turn on" in the agent's workspace picker, switch it on,
    // press Back, and the picker reloads with the note gone; Back without switching it on leaves the note.
    override suspend fun requestImportAccess(): Boolean {
        val folders = FlavorFeatures.sharedFolders ?: return false
        val id = UUID.randomUUID().toString()
        val done = DevelopRequests.registerAccess(id)
        context.startActivity(DevelopFilesAccessActivity.intent(context, id))
        try {
            done.await()
        } finally {
            DevelopRequests.forgetAccess(id)
        }
        return folders.canRead()
    }

    override fun checkPath(normalized: String) = DevelopRules.checkPath(normalized)

    override fun checkSize(normalized: String, bytes: Long) = DevelopRules.checkSize(normalized, bytes)

    override val maxFiles: Int get() = BarebonePaths.active.maxFiles

    override fun checkManifest(manifestJson: String, slug: String) = DevelopRules.checkManifest(manifestJson, slug)

    override fun declaredCapabilities(manifestJson: String): List<String> = DevelopRules.declaredCapabilities(manifestJson)

    override fun manifestName(manifestJson: String): String? = DevelopRules.manifestName(manifestJson)

    override suspend fun lint(files: Map<String, String>): List<DevelopFinding> {
        val raw = BareboneLintEngine.run(context, files, "app")
        return runCatching { BareboneLintFormat.parse(raw) }.getOrDefault(emptyList())
            .map { DevelopFinding(it.path, it.line, it.col, it.id, it.severity, it.message) }
    }

    override suspend fun confirmApply(review: DevelopReview): Boolean {
        val id = UUID.randomUUID().toString()
        val decision = DevelopRequests.registerApply(id, review)
        context.startActivity(DevelopApplyActivity.intent(context, id))
        return try {
            decision.await()
        } finally {
            DevelopRequests.forgetApply(id)
        }
    }

    override suspend fun afterApply(slug: String, manifestChanged: Boolean) {
        // Metadata only (name, declared capabilities, triggers, handlers): grants are never touched, and a capability the
        // manifest dropped loses its grant.
        runCatching { app.repository.ensureWorkspaceApp(slug) }
        myApps.bumpPreview()
        // The errors recorded for the old version are not the new version's: develop.logs starts empty after an apply.
        app.repository.bySlug(slug)?.let { DevelopLogs.clear(it.id) }
    }
}

/**
 * The launcher's own file and manifest rules as the `develop` methods apply them (the same [BarebonePaths] and
 * [InstallGate] an install uses). Pure, so the unit tests run them without a phone.
 */
object DevelopRules {
    fun checkPath(normalized: String) {
        val rel = BarebonePaths.parse(normalized)
        if (rel.normalized != normalized) throw IllegalArgumentException("invalid path")
    }

    fun checkSize(normalized: String, bytes: Long) = BarebonePaths.requireContentSize(BarebonePaths.parse(normalized), bytes)

    fun checkManifest(manifestJson: String, slug: String) {
        InstallGate.require(manifestJson, slug)
        try {
            BareboneManifestParser.parse(manifestJson)
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("manifest.json is not valid: ${e.message?.lineSequence()?.firstOrNull()}")
        }
    }

    fun declaredCapabilities(manifestJson: String): List<String> {
        runCatching { BareboneManifestParser.parse(manifestJson).capabilities.map { it.first.id } }.getOrNull()?.let { return it }
        // Unreadable by the parser: the ids the text names, so the screen still shows what it can.
        val root = runCatching { Json.parseToJsonElement(manifestJson) as? JsonObject }.getOrNull() ?: return emptyList()
        return (root["capabilities"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull }
    }

    fun manifestName(manifestJson: String): String? =
        runCatching { BareboneManifestParser.parse(manifestJson).name }.getOrNull()
}

/** The screens' side of one pending apply or access request: the module awaits, the activity completes. */
object DevelopRequests {
    class PendingApply(val review: DevelopReview, val decision: CompletableDeferred<Boolean>)

    private val applies = java.util.concurrent.ConcurrentHashMap<String, PendingApply>()

    fun registerApply(id: String, review: DevelopReview): CompletableDeferred<Boolean> =
        CompletableDeferred<Boolean>().also { applies[id] = PendingApply(review, it) }

    fun apply(id: String): PendingApply? = applies[id]

    fun forgetApply(id: String) {
        applies.remove(id)?.decision?.complete(false)
    }

    private val accesses = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    fun registerAccess(id: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { accesses[id] = it }

    fun accessReturned(id: String) {
        accesses[id]?.complete(Unit)
    }

    fun forgetAccess(id: String) {
        accesses.remove(id)?.complete(Unit)
    }
}
