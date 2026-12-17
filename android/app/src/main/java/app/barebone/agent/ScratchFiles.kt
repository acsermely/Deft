package app.barebone.agent

import app.barebone.util.toHex
import app.barebone.workspace.WorkspaceFiles
import java.io.File
import java.security.MessageDigest

/**
 * The session's scratch folder, read-only to the agent as `scratch/...` through files.read / files.grep /
 * files.glob / files.list. Large results live here as files instead of in the conversation, the way Cursor writes
 * long tool output to files the agent greps: a fetched page costs a short receipt, not 32 KB of context, and a page
 * fetched twice is read from disk. Three folders, all inside the session's own folder (deleted with the session):
 * `fetch/<host>/<path>` (web.fetch, net.test), `verify/<tool>-<n>.txt` (verify and test reports), `preview/run-<n>.txt`
 * (the full recording of an apps.preview run) and `tool-out/<id>.txt` (any other result cut for size). No Android, so
 * it is unit-tested.
 */
class ScratchFiles(private val root: File) {
    /** URL -> scratch path of pages fetched in this session. */
    private val fetched = HashMap<String, String>()

    fun pathOf(url: String): String? = synchronized(fetched) { fetched[url] }

    /** Saves a fetched page; the same URL always maps to the same file. Returns its `scratch/...` path. */
    fun saveFetch(url: String, text: String): String {
        val rel = "fetch/" + fetchName(url)
        write(rel, text)
        synchronized(fetched) { fetched[url] = "$PREFIX$rel" }
        return "$PREFIX$rel"
    }

    /** Saves a verify or test report as `verify/<tool>-<n>.txt` and returns its `scratch/...` path. */
    fun saveReport(tool: String, text: String): String {
        val dir = File(root, "verify").apply { mkdirs() }
        val base = tool.replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val n = (dir.list().orEmpty().count { it.startsWith("$base-") }) + 1
        val rel = "verify/$base-$n.txt"
        write(rel, text)
        return "$PREFIX$rel"
    }

    /** Saves an apps.preview recording as `preview/run-<n>.txt` and returns its `scratch/...` path. */
    fun savePreview(trace: String): String {
        val dir = File(root, "preview").apply { mkdirs() }
        val n = dir.list().orEmpty().count { it.startsWith("run-") } + 1
        val rel = "preview/run-$n.txt"
        write(rel, trace)
        return "$PREFIX$rel"
    }

    /** The newest apps.preview recording's `scratch/...` path, or null. */
    fun latestPreview(): String? =
        File(root, "preview").listFiles().orEmpty().filter { it.isFile }.maxByOrNull { it.lastModified() }
            ?.let { "${PREFIX}preview/${it.name}" }

    fun read(path: String): String {
        val file = resolve(path)
        if (!file.isFile) throw IllegalArgumentException("no such scratch file: $path (files.glob pattern=\"scratch/**\" lists them)")
        return file.readText()
    }

    fun list(path: String): String {
        val dir = if (path.trimEnd('/') == PREFIX.trimEnd('/')) root else resolve(path)
        if (!dir.isDirectory) throw IllegalArgumentException("no such scratch folder: $path")
        val entries = dir.listFiles().orEmpty()
            .filter { dir != root || it.name in FOLDERS }
            .sortedBy { it.name }
            .take(WorkspaceFiles.LIST_MAX_ENTRIES)
        if (entries.isEmpty()) return "(empty)"
        return entries.joinToString("\n") { f ->
            if (f.isDirectory) "${f.name}/" else "${f.name} ${WorkspaceFiles.formatSize(f.length())}"
        }
    }

    fun glob(pattern: String): String {
        val pat = pattern.removePrefix(PREFIX)
        val out = files().map { it.first }.filter { WorkspaceFiles.globMatches(it, pat.ifBlank { "**/*" }) }
        return if (out.isEmpty()) "no files" else out.take(WorkspaceFiles.LIST_MAX_ENTRIES).joinToString("\n") { "$PREFIX$it" }
    }

    /** Case-insensitive grep over scratch files, [glob] relative to the scratch root (with or without `scratch/`). */
    fun grep(pattern: String, glob: String?, context: Int): String {
        val ctx = context.coerceIn(0, WorkspaceFiles.GREP_MAX_CONTEXT)
        val (regex, literal) = WorkspaceFiles.compileGrep(pattern)
        val pat = glob?.removePrefix(PREFIX)?.ifBlank { null }
        val blocks = mutableListOf<String>()
        var extra = 0
        for ((rel, file) in files()) {
            if (pat != null && !WorkspaceFiles.globMatches(rel, pat)) continue
            val lines = runCatching { file.readText().split('\n') }.getOrNull() ?: continue
            lines.forEachIndexed { i, line ->
                if (!regex.matcher(line).find()) return@forEachIndexed
                if (blocks.size >= WorkspaceFiles.GREP_MAX_HITS) {
                    extra++
                    return@forEachIndexed
                }
                blocks += WorkspaceFiles.grepHitBlock("$PREFIX$rel", lines, i, ctx)
            }
        }
        val body = if (blocks.isEmpty()) "no matches" else blocks.joinToString(if (ctx > 0) "\n--\n" else "\n")
        val footer = buildList {
            if (literal) add("[treated as literal: invalid regex]")
            if (extra > 0) add("… $extra more matches. Narrow the pattern or glob.")
        }
        return if (footer.isEmpty()) body else body + "\n" + footer.joinToString("\n")
    }

    private fun files(): List<Pair<String, File>> =
        FOLDERS.flatMap { folder ->
            File(root, folder).walkTopDown().filter { it.isFile }.map { f ->
                f.relativeTo(root).path.replace('\\', '/') to f
            }.toList()
        }.sortedBy { it.first }

    private fun write(rel: String, text: String) {
        val file = File(root, rel)
        file.parentFile?.mkdirs()
        file.writeText(text)
        trim()
    }

    /** Keeps the folder under [MAX_BYTES] by dropping the oldest fetched pages and reports. */
    private fun trim() {
        val all = files().map { it.second }
        var total = all.sumOf { it.length() }
        if (total <= MAX_BYTES) return
        for (f in all.sortedBy { it.lastModified() }) {
            if (total <= MAX_BYTES) break
            total -= f.length()
            f.delete()
            synchronized(fetched) { fetched.values.removeAll { it == "$PREFIX${f.relativeTo(root).path.replace('\\', '/')}" } }
        }
    }

    private fun resolve(path: String): File {
        val rel = path.trim().removePrefix("./").removePrefix(PREFIX).trimStart('/')
        val first = rel.substringBefore('/')
        if (first !in FOLDERS) throw IllegalArgumentException("scratch paths start with scratch/fetch, scratch/verify, scratch/preview or scratch/tool-out")
        val file = File(root, rel).canonicalFile
        val base = root.canonicalFile
        if (!file.path.startsWith(base.path + File.separator)) throw IllegalArgumentException("path escapes scratch/")
        return file
    }

    companion object {
        const val PREFIX = "scratch/"
        private val FOLDERS = setOf("fetch", "verify", "preview", "tool-out")
        private const val MAX_BYTES = 20L * 1024 * 1024
        private const val OUTLINE_MAX = 60
        private const val PREVIEW_LINES = 30

        fun isScratch(path: String): Boolean {
            val p = path.trim().removePrefix("./")
            return p == "scratch" || p.startsWith(PREFIX)
        }

        /** `host/path` with a short hash for the query, safe as a relative file path. */
        fun fetchName(url: String): String {
            val noScheme = url.substringAfter("://")
            val hostAndPath = noScheme.substringBefore('?').substringBefore('#')
            val host = hostAndPath.substringBefore('/').lowercase().replace(Regex("[^a-z0-9.-]"), "_")
            var path = hostAndPath.substringAfter('/', "").trimEnd('/')
            path = path.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
                .joinToString("/") { it.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80) }
            if (path.isEmpty()) path = "index"
            val query = url.substringAfter('?', "").substringBefore('#')
            if (query.isNotEmpty()) path += "_" + shortHash(query)
            if (!path.substringAfterLast('/').contains('.')) path += ".txt"
            return "$host/$path"
        }

        private fun shortHash(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(4).toByteArray().toHex()

        private val DEFINITION = Regex(
            """^\s*(?:(?:public|private|internal|fileprivate|open|final|static|override|export|default|async|abstract|protected|@\w+)\s+)*""" +
                """(?:func|class|struct|enum|protocol|extension|interface|function|def|fn|object|typealias|type|trait|impl|module)\b""",
        )
        private val ASSIGNED_FUNCTION = Regex("""^\s*(?:export\s+)?(?:const|let|var)\s+\w+\s*=\s*(?:async\s*)?(?:function|\()""")
        private val HEADING = Regex("""^#{1,4}\s+\S""")

        /** Reports up to this size come back whole; bigger ones are saved and condensed. */
        const val REPORT_INLINE = 3 * 1024

        /** Fetched text up to this size comes back whole (and is still saved); bigger pages get a receipt. */
        const val FETCH_INLINE = 4 * 1024

        private val FINDING = Regex("""\b(ERROR|FAIL|FAILED|WARN|WARNING|UNTRUSTED|error|fail|failed|Uncaught|TypeError|ReferenceError|SyntaxError)\b""")

        /**
         * A long verify or test report cut to what decides the next step: its first lines (the verdict) and every
         * line naming an error, failure or warning, up to [REPORT_INLINE]; the rest is in the saved file.
         */
        fun condense(path: String, report: String): String {
            val lines = report.split('\n')
            val head = lines.take(3)
            val findings = lines.drop(3).filter { FINDING.containsMatchIn(it) }
            val out = StringBuilder()
            for (l in head + findings) {
                val piece = l.take(300)
                if (out.length + piece.length + 1 > REPORT_INLINE) break
                if (out.isNotEmpty()) out.append('\n')
                out.append(piece)
            }
            val shown = out.toString().count { it == '\n' } + 1
            out.append("\n\n[").append(lines.size).append("-line report, ").append(shown)
                .append(" lines shown (verdict and findings). Full report: ").append(path)
                .append(". files.grep glob=\"").append(path).append("\" for the rest.]")
            return out.toString()
        }

        /**
         * What the agent gets back instead of the file: path, size, an outline (definitions or headings with line
         * numbers) or the first lines, and how to read on.
         */
        fun receipt(path: String, text: String, reused: Boolean = false): String {
            val lines = text.split('\n')
            val outline = lines.withIndex()
                .filter { (_, l) -> DEFINITION.containsMatchIn(l) || ASSIGNED_FUNCTION.containsMatchIn(l) || HEADING.containsMatchIn(l) }
                .take(OUTLINE_MAX)
                .map { (i, l) -> "${i + 1}: ${l.trim().take(120)}" }
            return buildString {
                append(if (reused) "Already fetched in this session, not downloaded again: " else "Saved to ")
                append(path).append(" (").append(WorkspaceFiles.formatSize(text.length.toLong())).append(", ")
                append(lines.size).append(" lines).\n")
                if (outline.size >= 3) {
                    append("Outline:\n").append(outline.joinToString("\n")).append('\n')
                } else {
                    append("First lines:\n").append(lines.take(PREVIEW_LINES).joinToString("\n") { it.take(200) }).append('\n')
                }
                append("Read only what you need: files.grep pattern=\"…\" glob=\"").append(path)
                append("\", then files.read path=\"").append(path).append("\" line=N limit=80.")
            }
        }
    }
}
