package app.deft.workspace

import android.content.Context
import android.os.Environment
import app.deft.catalog.Capability
import app.deft.registry.WebAppManifest
import kotlinx.serialization.json.Json
import java.io.File

object StorageMigration {
    const val PREF = "fl_storage"
    const val PREF_NOTICE = "removed_url_apps_notice"
    private const val MARKER = "deft/.migrated-v1"
    private const val REPAIR_MARKER = "deft/.migrated-v2"
    private const val IMPORT_PREFIX = ".import-"

    data class Report(
        val copied: List<String>,
        val skipped: List<String>,
        val canvasMoved: Boolean,
    ) {
        fun text(): String = buildString {
            appendLine("Deft storage migration")
            if (copied.isEmpty() && skipped.isEmpty() && !canvasMoved) {
                appendLine("Nothing to copy.")
            }
            if (canvasMoved) appendLine("Moved home canvas to deft/canvas/home.")
            copied.forEach { appendLine("copied $it") }
            skipped.forEach { appendLine("skipped $it") }
        }
    }

    fun marker(context: Context): File = File(context.filesDir, MARKER)

    fun reportFile(context: Context): File = File(context.filesDir, "deft/migration.txt")

    fun localRoot(context: Context): File = File(context.filesDir, "deft/local").canonicalFile

    fun canvasRoot(context: Context): File = File(context.filesDir, "deft/canvas/home").canonicalFile

    fun bundledRoot(context: Context): File = File(context.filesDir, "deft/bundled").canonicalFile

    fun markUrlAppsNoticeSeen(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_NOTICE, true)
            .apply()
    }

    fun run(context: Context): Report {
        val marker = marker(context)
        localRoot(context).mkdirs()
        canvasRoot(context).mkdirs()
        // No import runs at startup, so any temp folder is left over from a crash mid-import.
        localRoot(context).listFiles()?.forEach { if (it.name.startsWith(IMPORT_PREFIX)) it.deleteRecursively() }
        val copied = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val canvasMoved = migrateOldCanvas(context)
        rewriteLegacyManifests(localRoot(context))

        if (marker.isFile) {
            repairEmptyCopies(context)
            return Report(copied, skipped, canvasMoved)
        }

        val docs = sharedRoot()
        if (docs.isDirectory) {
            val children = docs.listFiles()
            if (children != null) {
                for (folder in children) {
                    if (!folder.isDirectory) continue
                    val slug = runCatching { MyAppsStore.requireSlug(folder.name) }.getOrNull()
                    if (slug == null) {
                        skipped += "${folder.name}: slug must be 1-40 chars [a-z0-9-]"
                        continue
                    }
                    val dest = File(localRoot(context), slug)
                    val result = copyProject(folder, dest)
                    copied += result.copied
                    skipped += result.skipped
                    // Scoped storage lists the folders under Documents/ but hides files this app did not create
                    // (an earlier install, a file manager, adb push). Such a folder copies nothing: leave no empty
                    // project behind. The agent harness lists it from Documents/myapps and copies it when picked.
                    if (result.copied.isEmpty() && result.skipped.isEmpty()) removeIfEmpty(dest)
                }
            }
        }
        rewriteLegacyManifests(localRoot(context))
        val report = Report(copied, skipped, canvasMoved)
        writeReport(context, report)
        marker.parentFile?.mkdirs()
        marker.writeText("v1\n")
        File(context.filesDir, REPAIR_MARKER).writeText("v2\n")
        return report
    }

    /** Installs migrated before the check above got one empty folder per hidden Documents/myapps project. Once. */
    private fun repairEmptyCopies(context: Context) {
        val repaired = File(context.filesDir, REPAIR_MARKER)
        if (repaired.isFile) return
        localRoot(context).listFiles()?.forEach { if (it.isDirectory) removeIfEmpty(it) }
        repaired.writeText("v2\n")
    }

    /** Where workspaces lived before private storage, and where people still drop app folders. */
    fun sharedRoot(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
        "myapps",
    )

    /**
     * Where Export folder copies an app for a computer. Kept out of [sharedRoot] so the folders written
     * here never show up in the agent panel's list of apps to import.
     */
    fun exportRoot(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
        "deft-export",
    )

    /**
     * Whether the files in [sharedRoot] can be read. Folder names are visible without it, but files another install
     * or app created are hidden until the user turns on All files access.
     */
    fun canReadShared(): Boolean = Environment.isExternalStorageManager()

    /** A folder in [sharedRoot] with no workspace of the same name yet. */
    data class SharedApp(val slug: String, val name: String)

    fun listShared(context: Context): List<SharedApp> {
        val local = localRoot(context)
        return sharedRoot().listFiles().orEmpty()
            .filter { it.isDirectory }
            .mapNotNull { folder ->
                val slug = runCatching { MyAppsStore.requireSlug(folder.name) }.getOrNull() ?: return@mapNotNull null
                if (File(File(local, slug), "manifest.json").isFile) return@mapNotNull null
                val manifest = File(folder, "manifest.json")
                // An empty folder can't become an app; one whose files are hidden may still hold one.
                if (canReadShared() && !manifest.isFile) return@mapNotNull null
                val name = runCatching { org.json.JSONObject(manifest.readText()).optString("name") }
                    .getOrNull()?.takeIf { it.isNotBlank() } ?: slug
                SharedApp(slug, name)
            }
            .sortedBy { it.slug }
    }

    /** Copies Documents/myapps/<slug> into private storage. The original stays. Returns the slug. */
    fun importShared(context: Context, slug: String): String {
        val clean = MyAppsStore.requireSlug(slug)
        val src = File(sharedRoot(), clean)
        if (!File(src, "manifest.json").isFile) {
            throw IllegalStateException(
                if (canReadShared()) "Documents/myapps/$clean has no manifest.json" else "Turn on All files access for Deft",
            )
        }
        val local = localRoot(context)
        val dest = File(local, clean)
        // A leftover folder with no manifest and no files is junk from an old failed import: clear it so the
        // rename below can take its place. One that holds files is the user's; it is never replaced or merged into.
        if (dest.isDirectory && !File(dest, "manifest.json").isFile) removeIfEmpty(dest)
        if (dest.exists()) throw IllegalStateException("app $clean already exists")
        // Copy into a hidden sibling and rename once manifest.json made it, so a failure partway never leaves a
        // half-imported project. The ".import-" name fails the slug pattern, so listProjects and listShared skip it.
        val temp = File(local, "$IMPORT_PREFIX$clean-${System.nanoTime()}")
        try {
            val result = copyProject(src, temp)
            if (!File(temp, "manifest.json").isFile) {
                throw IllegalStateException(result.skipped.firstOrNull() ?: "could not copy $clean")
            }
            if (!temp.renameTo(dest)) throw IllegalStateException("could not create $clean")
        } finally {
            if (temp.exists()) temp.deleteRecursively()
        }
        rewriteLegacyManifests(local)
        return clean
    }

    /** Deletes [dir] if no file exists anywhere under it. */
    private fun removeIfEmpty(dir: File) {
        if (dir.walkTopDown().none { it.isFile }) dir.deleteRecursively()
    }

    fun rewriteLegacyManifests(root: File) {
        if (!root.isDirectory) return
        root.listFiles()?.forEach { folder ->
            if (!folder.isDirectory) return@forEach
            val file = File(folder, "manifest.json")
            if (!file.isFile) return@forEach
            val raw = runCatching { file.readText() }.getOrNull() ?: return@forEach
            runCatching {
                val old = org.json.JSONObject(raw)
                // Only old-format manifests: they carry requiredCapabilities and no "deft" version key.
                if (!old.has("requiredCapabilities") || old.has("deft")) return@forEach
                val parsed = Json { ignoreUnknownKeys = true }
                    .decodeFromString(WebAppManifest.serializer(), raw)
                val name = (parsed.name ?: parsed.short_name ?: folder.name).take(30)
                val caps = parsed.requiredCapabilities
                    .flatMap { Capability.migrateStoredId(it) }
                    .distinct()
                val next = org.json.JSONObject()
                next.put("deft", 1)
                next.put("id", folder.name)
                next.put("name", name)
                next.put("version", old.optString("version", "0.1.0"))
                next.put("profile", "myapp")
                next.put("start_url", parsed.start_url ?: "./index.html")
                next.put(
                    "capabilities",
                    org.json.JSONArray(
                        caps.map { cap ->
                            org.json.JSONObject()
                                .put("id", cap.id)
                                .put("reason", "Migrated from an older capability id")
                        },
                    ),
                )
                next.put("network", old.optJSONArray("network") ?: org.json.JSONArray())
                // Keep fields this migration does not own (icons, description, ...).
                for (key in old.keys()) {
                    if (key == "requiredCapabilities" || key == "short_name" || next.has(key)) continue
                    next.put(key, old.get(key))
                }
                file.writeText(next.toString(2) + "\n")
            }
        }
    }

    private fun migrateOldCanvas(context: Context): Boolean {
        val old = File(context.filesDir, "home-canvas")
        val dest = canvasRoot(context)
        if (!old.isDirectory) return false
        if (File(dest, "index.html").isFile) return false
        dest.mkdirs()
        old.copyRecursively(dest, overwrite = false)
        return true
    }

    private data class CopyResult(val copied: List<String>, val skipped: List<String>)

    private fun copyProject(src: File, dest: File): CopyResult {
        val copied = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        dest.mkdirs()
        src.walkTopDown().forEach { file ->
            if (!file.isFile) return@forEach
            val rel = file.relativeTo(src).path.replace('\\', '/')
            val parsed = runCatching { DeftPaths.parse(rel.lowercase()) }
            if (parsed.isFailure) {
                skipped += "${src.name}/$rel: ${parsed.exceptionOrNull()?.message}"
                return@forEach
            }
            val target = File(dest, parsed.getOrThrow().normalized)
            if (target.exists()) {
                skipped += "${src.name}/$rel: already present"
                return@forEach
            }
            runCatching {
                DeftPaths.requireContentSize(parsed.getOrThrow(), file.length())
                target.parentFile?.mkdirs()
                file.copyTo(target, overwrite = false)
                copied += "${dest.name}/${parsed.getOrThrow().normalized}"
            }.onFailure { skipped += "${src.name}/$rel: ${it.message}" }
        }
        return CopyResult(copied, skipped)
    }

    private fun writeReport(context: Context, report: Report) {
        val file = reportFile(context)
        file.parentFile?.mkdirs()
        file.writeText(report.text())
    }
}
