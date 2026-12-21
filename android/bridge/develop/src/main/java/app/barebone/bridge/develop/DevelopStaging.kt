package app.barebone.bridge.develop

import app.barebone.bridge.files.FilesText
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * The staged version of one workspace for one developing app: a folder of changed files and a list of deleted paths
 * kept beside the live app, never in it. Reads see the live files with the staged ones laid over them; nothing here
 * writes below [liveRoot] (only [DevelopModule]'s apply does, from a snapshot the user confirmed).
 *
 * Layout of [stageDir]: `files/<path>` the staged content, `deleted.txt` one deleted live path per line.
 * Paths given in are already normalised ([DevelopPaths.normalize]).
 */
class DevelopStaging(liveRoot: File, private val stageDir: File) {
    private val live: File = liveRoot.canonicalFile
    private val filesDir = File(stageDir, "files")
    private val deletedFile = File(stageDir, "deleted.txt")

    class Entry(val rel: String, val file: File, val staged: Boolean)

    enum class State(val wire: String) { ADDED("added"), MODIFIED("modified"), DELETED("deleted") }

    /** One difference between the live app and the staged version; [before] is null for an added file, [after] for a deleted one. */
    class Change(val path: String, val state: State, val before: ByteArray?, val after: ByteArray?)

    /** Regular files below [root], without following a symlink (a linked file or folder is not part of the app). */
    private fun walk(root: File): Map<String, File> {
        val out = sortedMapOf<String, File>()
        if (!root.isDirectory) return out
        val base = root.canonicalFile
        var seen = 0
        fun go(dir: File, prefix: String, depth: Int) {
            if (depth > DevelopPaths.MAX_DEPTH + 1) return
            for (child in dir.listFiles().orEmpty().sortedBy { it.name }) {
                if (++seen > MAX_NODES) return
                if (child.name.startsWith(".") || Files.isSymbolicLink(child.toPath())) continue
                val rel = if (prefix.isEmpty()) child.name else prefix + "/" + child.name
                if (child.isDirectory) go(child, rel, depth + 1) else if (child.isFile) out[rel] = child
            }
        }
        go(base, "", 0)
        return out
    }

    fun liveFiles(): Map<String, File> = walk(live)

    private fun stagedFiles(): Map<String, File> = walk(filesDir)

    /** Bytes of the files staged now. */
    fun stagedSize(): Long = stagedFiles().values.sumOf { it.length() }

    fun tombstones(): Set<String> =
        if (deletedFile.isFile) deletedFile.readLines().filter { it.isNotBlank() }.toSet() else emptySet()

    private fun saveTombstones(set: Set<String>) {
        if (set.isEmpty()) {
            deletedFile.delete()
            return
        }
        stageDir.mkdirs()
        FilesText.writeAtomic(deletedFile, set.sorted().joinToString("\n").toByteArray())
    }

    /** The files of the staged version, by path: live files not deleted, replaced by staged ones. */
    fun merged(): Map<String, Entry> {
        val out = sortedMapOf<String, Entry>()
        val dead = tombstones()
        for ((rel, f) in liveFiles()) if (rel !in dead) out[rel] = Entry(rel, f, false)
        for ((rel, f) in stagedFiles()) out[rel] = Entry(rel, f, true)
        return out
    }

    /** True when [path] exists in the live app. */
    fun inLive(path: String): Boolean = liveFiles().containsKey(path)

    /** Stages [bytes] as [path]. True when the file is new to the staged version. Throws when it would clash with a folder or a file. */
    fun write(path: String, bytes: ByteArray): Boolean {
        val now = merged()
        if (now.keys.any { it.startsWith("$path/") }) throw IllegalArgumentException("$path is a folder")
        var parent = path.substringBeforeLast('/', "")
        while (parent.isNotEmpty()) {
            if (now.containsKey(parent)) throw IllegalArgumentException("$parent is a file, not a folder")
            parent = parent.substringBeforeLast('/', "")
        }
        val target = DevelopPaths.resolveInside(filesDir.also { it.mkdirs() }, path)
        target.parentFile?.mkdirs()
        FilesText.writeAtomic(target, bytes)
        val dead = tombstones()
        if (path in dead) saveTombstones(dead - path)
        return !now.containsKey(path)
    }

    /** Deletes [path] from the staged version. Throws when there is no such file. */
    fun delete(path: String) {
        val now = merged()
        if (!now.containsKey(path)) {
            if (now.keys.any { it.startsWith("$path/") }) throw IllegalArgumentException("$path is a folder; delete its files")
            throw IllegalArgumentException("no such file: $path")
        }
        val staged = File(filesDir, path)
        if (staged.isFile) {
            staged.delete()
            pruneEmpty(staged.parentFile)
        }
        if (liveFiles().containsKey(path)) saveTombstones(tombstones() + path)
    }

    private fun pruneEmpty(dir: File?) {
        var d = dir
        val stop = filesDir.canonicalFile
        while (d != null && d.canonicalFile != stop && d.isDirectory && d.list().isNullOrEmpty()) {
            val parent = d.parentFile
            d.delete()
            d = parent
        }
    }

    /** The differences between the live app and the staged version; a staged file equal to the live one is none. */
    fun changes(): List<Change> {
        val liveNow = liveFiles()
        val out = ArrayList<Change>()
        for ((rel, f) in stagedFiles()) {
            val after = f.readBytes()
            val l = liveNow[rel]
            if (l == null) {
                out += Change(rel, State.ADDED, null, after)
            } else {
                val before = l.readBytes()
                if (!before.contentEquals(after)) out += Change(rel, State.MODIFIED, before, after)
            }
        }
        for (rel in tombstones()) {
            val l = liveNow[rel] ?: continue
            out += Change(rel, State.DELETED, l.readBytes(), null)
        }
        return out.sortedBy { it.path }
    }

    /** Drops every staged change. The number of changes dropped (as [changes] counted them). */
    fun discard(): Int {
        val n = changes().size
        stageDir.deleteRecursively()
        return n
    }

    /** After an apply: forgets the staged entries that are what was applied, and keeps any that changed meanwhile. */
    fun clearApplied(applied: List<Change>) {
        var dead = tombstones()
        for (c in applied) {
            when (c.state) {
                State.DELETED -> dead = dead - c.path
                else -> {
                    val f = File(filesDir, c.path)
                    if (f.isFile && f.readBytes().contentEquals(c.after)) {
                        f.delete()
                        pruneEmpty(f.parentFile)
                    }
                }
            }
        }
        saveTombstones(dead)
        // Staged copies that now equal the live file carry no change; drop them too.
        val liveNow = liveFiles()
        for ((rel, f) in stagedFiles()) {
            val l = liveNow[rel] ?: continue
            if (l.readBytes().contentEquals(f.readBytes())) {
                f.delete()
                pruneEmpty(f.parentFile)
            }
        }
    }

    /** Copies the staged version of the app into [into] (emptied first) for the preview. */
    fun materialize(into: File) {
        into.deleteRecursively()
        into.mkdirs()
        for ((rel, e) in merged()) {
            val target = File(into, rel)
            target.parentFile?.mkdirs()
            e.file.copyTo(target, overwrite = true)
        }
    }

    companion object {
        const val MAX_NODES = 20_000

        fun sha256(bytes: ByteArray?): String? = bytes?.let {
            MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { b -> "%02x".format(b) }
        }
    }
}
