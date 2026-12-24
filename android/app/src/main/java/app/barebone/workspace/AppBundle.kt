package app.barebone.workspace

import app.barebone.registry.BareboneManifest
import app.barebone.registry.BareboneManifestParser
import app.barebone.registry.InstallGate
import app.barebone.ui.develop.DevelopRules
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * A portable app file (`<slug>.barebone`): a plain ZIP whose entries are the app folder's files at the root, with `/`
 * separators and no wrapper folder. `manifest.json` is the format's only required entry; its `"barebone": 1` is the
 * version. The desktop app reads and writes the same layout, so a file made on one side opens on the other.
 *
 * Pure logic on streams and folders (no Android UI), so the unit tests run it on the JVM. Bundles are unsigned:
 * nothing here makes an app trusted, and the install sheet says so.
 */
object AppBundle {
    const val MIME = "application/vnd.barebone.app+zip"
    const val EXTENSION = "barebone"
    private const val MANIFEST = "manifest.json"

    /** Hidden sibling a replaced app is moved to while its new version is put in place. See [recoverReplaced]. */
    const val REPLACED_PREFIX = ".replaced-"

    /** A refusal of the whole file. The message is one sentence, shown to the person as it is. */
    class Refused(message: String) : IllegalArgumentException(message)

    /** A bundle that passed every check, unpacked into the folder [read] was given. */
    class Unpacked(val folder: File, val manifest: BareboneManifest) {
        val slug: String get() = slugFor(manifest)
        val name: String get() = manifest.name
    }

    /**
     * Writes the app in [folder] as a bundle: `manifest.json` first, then the other files sorted by path. Only files
     * whose path passes [BarebonePaths.parse] are written, as an export does; saved data and grants never live in the
     * folder, so they are never written. Closes nothing: [out] stays the caller's.
     */
    fun write(folder: File, out: OutputStream) {
        val files = AppTree(folder).files().filterKeys { runCatching { BarebonePaths.parse(it) }.isSuccess }
        if (files[MANIFEST] == null) throw IllegalStateException("this app has no manifest.json")
        val order = listOf(MANIFEST) + files.keys.filter { it != MANIFEST }.sorted()
        ZipOutputStream(out).use { zip ->
            for (name in order) {
                zip.putNextEntry(ZipEntry(name))
                files.getValue(name).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * Reads a bundle from [input] into [into] (an existing, empty folder), checking every rule before a file is kept.
     * The stream is first copied to a scratch file in [scratch], because a ZIP's table of contents sits at its end
     * and some writers put sizes only there; the scratch file is deleted before this returns. Every entry's content is
     * counted as it is decompressed, so a small file that expands past its cap is refused, whatever its headers say.
     * On refusal, [into] may hold partial files: the caller deletes it.
     */
    fun read(input: InputStream, scratch: File, into: File): Unpacked {
        val limits = BarebonePaths.active
        val spill = File.createTempFile("bundle-", ".zip", scratch)
        try {
            // Compressed size can only exceed the content size by ZIP's own headers; anything bigger is not a bundle.
            copyCapped(input, spill, limits.maxPackageBytes + limits.maxFiles * 1024L + 64 * 1024)
            val zip = try {
                ZipFile(spill)
            } catch (e: IOException) {
                throw Refused("This is not a Barebone app file.")
            }
            zip.use { return unpack(it, into) }
        } finally {
            spill.delete()
        }
    }

    private fun unpack(zip: ZipFile, into: File): Unpacked {
        val limits = BarebonePaths.active
        val entries = zip.entries().toList().filter { !it.isDirectory }
        if (entries.size > limits.maxFiles) {
            throw Refused("This app has more than ${limits.maxFiles} files, which is more than Barebone allows.")
        }
        val seen = HashSet<String>()
        val plan = entries.map { entry ->
            val name = entry.name
            val rel = try {
                BarebonePaths.parse(name)
            } catch (e: IllegalArgumentException) {
                throw Refused("The file contains a path Barebone does not allow: ${e.message}")
            }
            // parse() tolerates some spellings (backslashes, doubled slashes); a bundle must use the normal form.
            if (rel.normalized != name) throw Refused("The file contains a path that is not in its normal form: $name")
            if (!seen.add(name)) throw Refused("The file lists $name twice.")
            entry to rel
        }
        if (plan.none { it.second.normalized == MANIFEST }) {
            throw Refused("This file has no manifest.json at its top level, so it is not an app.")
        }

        var total = 0L
        into.mkdirs()
        for ((entry, rel) in plan) {
            val target = File(into, rel.normalized)
            target.parentFile?.mkdirs()
            val cap = rel.maxBytes
            zip.getInputStream(entry).use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(8192)
                    var size = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        size += n
                        if (size > cap) {
                            val kind = if (rel.isBinary) "binary file" else "text file"
                            throw Refused("The $kind ${rel.normalized} is larger than $cap bytes once unpacked.")
                        }
                        total += n
                        if (total > limits.maxPackageBytes) {
                            throw Refused("This app is larger than ${limits.maxPackageBytes} bytes once unpacked.")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
        }

        val manifestText = File(into, MANIFEST).readText()
        try {
            DevelopRules.checkManifest(manifestText, "app")
        } catch (e: InstallGate.InstallRefusedException) {
            throw Refused(e.message.orEmpty())
        } catch (e: Exception) {
            throw Refused("manifest.json is not valid: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}")
        }
        val manifest = BareboneManifestParser.parse(manifestText)
        return Unpacked(into, manifest)
    }

    private fun copyCapped(input: InputStream, dest: File, cap: Long) {
        dest.outputStream().use { out ->
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > cap) throw Refused("This file is too big to be a Barebone app.")
                out.write(buf, 0, n)
            }
        }
    }

    /**
     * The folder name an unpacked bundle gets: the manifest's `id` when [MyAppsStore.requireSlug] takes it (the
     * manifest parser already requires its shape, so only the reserved names fail), else the name lowercased with each
     * run of other characters turned into `-`, trimmed to 40, else `app`.
     */
    fun slugFor(manifest: BareboneManifest): String {
        runCatching { MyAppsStore.requireSlug(manifest.id) }.getOrNull()?.let { return it }
        val derived = manifest.name.lowercase().replace(Regex("[^a-z0-9]+"), "-").take(40).trim('-')
        runCatching { MyAppsStore.requireSlug(derived) }.getOrNull()?.let { return it }
        return "app"
    }

    /**
     * The first free name for [slug] when the person chooses to keep both: `<slug>-2`, `-3`, ..., each within 40 chars.
     * [taken] says whether a name is already a folder.
     */
    fun keepBothSlug(slug: String, taken: (String) -> Boolean): String {
        var n = 2
        while (true) {
            val suffix = "-$n"
            val candidate = slug.take(40 - suffix.length).trimEnd('-') + suffix
            if (!taken(candidate)) return candidate
            n++
        }
    }

    /**
     * Moves the unpacked [staged] folder to `root/slug`. Without [replace] an existing folder is an error. With it the
     * old folder is first renamed to a `.replaced-` sibling and deleted only after the new one is in place, so a
     * failure, or a crash in between, leaves the old app where [recoverReplaced] can find it. The app's origin, saved
     * data and grants belong to its row in the database, not to this folder, so they carry over to the new version.
     */
    fun place(staged: File, root: File, slug: String, replace: Boolean) {
        val target = File(root, slug)
        if (!replace) {
            if (target.exists()) throw IllegalStateException("app $slug already exists")
            if (!staged.renameTo(target)) throw IllegalStateException("could not create $slug")
            return
        }
        val backup = File(root, "$REPLACED_PREFIX$slug.${System.nanoTime()}")
        if (target.exists() && !target.renameTo(backup)) throw IllegalStateException("could not replace $slug")
        if (!staged.renameTo(target)) {
            if (backup.exists()) backup.renameTo(target)
            throw IllegalStateException("could not replace $slug")
        }
        backup.deleteRecursively()
    }

    /**
     * Startup repair for [place]: a `.replaced-` folder whose app is missing is the old app, put back; one whose app is
     * present is left over from a finished replace, and is deleted. Run before imports are cleaned up.
     */
    fun recoverReplaced(root: File) {
        root.listFiles().orEmpty().filter { it.name.startsWith(REPLACED_PREFIX) }.forEach { backup ->
            val slug = backup.name.removePrefix(REPLACED_PREFIX).substringBeforeLast('.')
            val target = File(root, slug)
            if (target.exists()) backup.deleteRecursively() else backup.renameTo(target)
        }
    }
}
