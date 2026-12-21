package app.barebone.workspace

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import app.barebone.flavor.SharedFolders
import app.barebone.flavor.SharedFolders.SharedApp
import java.io.File

/**
 * app folders in `Documents/myapps` (import) and `Documents/barebone-export` (export). Reading files another
 * install created needs All files access (MANAGE_EXTERNAL_STORAGE), which only the full build declares.
 */
object SharedFoldersImpl : SharedFolders {

    override fun root(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
        "myapps",
    )

    override fun exportRoot(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
        "barebone-export",
    )

    /**
     * Folder names are visible without it, but files another install or app created are hidden until the user
     * turns on All files access.
     */
    override fun canRead(): Boolean = Environment.isExternalStorageManager()

    override fun allFilesAccessIntent(context: Context): Intent = Intent(
        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    )

    override fun list(context: Context): List<SharedApp> {
        val local = WorkspaceDirs.localRoot(context)
        return root().listFiles().orEmpty()
            .filter { it.isDirectory }
            .mapNotNull { folder ->
                val slug = runCatching { MyAppsStore.requireSlug(folder.name) }.getOrNull() ?: return@mapNotNull null
                if (File(File(local, slug), "manifest.json").isFile) return@mapNotNull null
                val manifest = File(folder, "manifest.json")
                // An empty folder can't become an app; one whose files are hidden may still hold one.
                if (canRead() && !manifest.isFile) return@mapNotNull null
                val name = runCatching { org.json.JSONObject(manifest.readText()).optString("name") }
                    .getOrNull()?.takeIf { it.isNotBlank() } ?: slug
                SharedApp(slug, name)
            }
            .sortedBy { it.slug }
    }

    /** Copies Documents/myapps/<slug> into private storage. The original stays. Returns the slug. */
    override fun import(context: Context, slug: String): String {
        val clean = MyAppsStore.requireSlug(slug)
        // Without All files access the folder may still be listed, but its files can't be read (after a reinstall
        // they belong to the old install), so the copy would come out empty. Say what to turn on instead.
        if (!canRead()) throw IllegalStateException("Barebone can't read Documents/myapps. Turn on All files access for Barebone in Android settings, then try again.")
        val src = File(root(), clean)
        val manifest = File(src, "manifest.json")
        if (!manifest.isFile) {
            throw IllegalStateException(
                if (canRead()) "Documents/myapps/$clean has no manifest.json" else "Turn on All files access for Barebone",
            )
        }
        val local = WorkspaceDirs.localRoot(context)
        val dest = File(local, clean)
        // An existing folder is the user's; it is never replaced or merged into.
        if (dest.exists()) throw IllegalStateException("app $clean already exists")
        // Copy into a hidden sibling and rename once manifest.json made it, so a failure partway never leaves a
        // half-imported project. The ".import-" name fails the slug pattern, so listProjects and list skip it.
        val temp = File(local, "${WorkspaceDirs.IMPORT_PREFIX}$clean-${System.nanoTime()}")
        try {
            val result = copyProject(src, temp)
            if (!File(temp, "manifest.json").isFile) {
                throw IllegalStateException(result.skipped.firstOrNull() ?: "Could not copy $clean: none of its files could be read")
            }
            if (!temp.renameTo(dest)) throw IllegalStateException("could not create $clean")
        } finally {
            if (temp.exists()) temp.deleteRecursively()
        }
        return clean
    }

    /**
     * Copies the app, with any edits made on top of an installed one, to `Documents/barebone-export/<slug>`
     * (or `<slug>-2`, `-3`… when that folder exists), for copying to a computer. It is not under
     * `Documents/myapps`, so the agent panel's folder picker never offers it as an app to import.
     * Needs All files access. Returns the folder.
     */
    // DEVICE-UNCHECKED (export): Export folder writes Documents/barebone-export/<slug> with All files access on, and the agent panel picker does not list it
    override fun export(store: MyAppsStore, slug: String): File {
        val clean = MyAppsStore.requireSlug(slug)
        if (!store.hasProject(clean)) throw IllegalArgumentException("unknown app $clean")
        if (!canRead()) throw IllegalStateException("Turn on All files access for Barebone")
        val root = exportRoot()
        root.mkdirs()
        // Copy into a hidden temp folder and rename at the end, so a failed copy never leaves a
        // half-written `<slug>` folder that the next export would then skip over as "taken".
        val tmp = File(root, ".$clean-tmp-${System.nanoTime()}")
        try {
            for ((rel, src) in store.tree(clean).files()) {
                // Overlay bookkeeping is not part of the app.
                if (runCatching { BarebonePaths.parse(rel) }.isFailure) continue
                val out = File(tmp, rel)
                out.parentFile?.mkdirs()
                src.copyTo(out)
            }
            if (!File(tmp, "manifest.json").isFile) throw IllegalStateException("could not write the export of $clean")
            var dest = File(root, clean)
            var n = 2
            while (dest.exists()) {
                dest = File(root, "$clean-$n")
                n++
            }
            if (!tmp.renameTo(dest)) throw IllegalStateException("could not write ${dest.path}")
            return dest
        } finally {
            tmp.deleteRecursively()
        }
    }

    private data class CopyResult(val copied: List<String>, val skipped: List<String>)

    private fun copyProject(src: File, dest: File): CopyResult {
        val copied = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        dest.mkdirs()
        src.walkTopDown().forEach { file ->
            if (!file.isFile) return@forEach
            val rel = file.relativeTo(src).path.replace('\\', '/')
            val parsed = runCatching { BarebonePaths.parse(rel.lowercase()) }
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
                BarebonePaths.requireContentSize(parsed.getOrThrow(), file.length())
                target.parentFile?.mkdirs()
                file.copyTo(target, overwrite = false)
                copied += "${dest.name}/${parsed.getOrThrow().normalized}"
            }.onFailure { skipped += "${src.name}/$rel: ${it.message}" }
        }
        return CopyResult(copied, skipped)
    }
}
