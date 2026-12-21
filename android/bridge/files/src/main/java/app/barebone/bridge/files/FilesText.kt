package app.barebone.bridge.files

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * One file or folder the search walks. FilesModule builds the nodes from the same resolved root a `files.read`
 * of that path would use (a File under the Downloads allowlist, or a DocumentFile under the picked tree), and
 * children come only from listing a node, so a walk never leaves the root it was given.
 */
interface FsNode {
    val name: String
    /** The path a caller passes back to the other files methods. */
    val path: String
    val isDir: Boolean
    val size: Long
    val lastModified: Long
    fun children(): List<FsNode>
    /** A stream of the content (the caller closes it), or null when it cannot be opened. */
    fun open(): InputStream?
}

/** A [FsNode] over java.io.File. [allowed] re-checks every child (symlinks) before it is walked. */
class FileNode(
    private val file: File,
    private val allowed: (File) -> Boolean,
) : FsNode {
    override val name: String get() = file.name
    override val path: String get() = file.path
    override val isDir: Boolean get() = file.isDirectory
    override val size: Long get() = if (file.isFile) file.length() else 0
    override val lastModified: Long get() = file.lastModified()
    override fun children(): List<FsNode> =
        file.listFiles()?.filter { runCatching { allowed(it.canonicalFile) }.getOrDefault(false) }
            ?.sortedBy { it.name }?.map { FileNode(it, allowed) } ?: emptyList()

    override fun open(): InputStream? = runCatching { file.inputStream() }.getOrNull()
}

/** Text helpers behind files.read ranges, files.edit and the search (pure, so JVM tests cover them). */
object FilesText {
    const val MAX_TEXT = 5L * 1024 * 1024
    const val GREP_FILE_MAX = 2 * 1024 * 1024
    const val GREP_DEFAULT = 200
    const val GREP_CAP = 2000
    const val GLOB_DEFAULT = 500
    const val GLOB_CAP = 5000
    const val MAX_NODES = 20_000
    const val MAX_DEPTH = 32
    const val PATTERN_MAX = 1000
    const val LINE_TEXT_MAX = 500
    const val GREP_TIMEOUT_MS = 10_000L
    const val LINE_REGEX_TIMEOUT_MS = 500L

    /** Temp file next to [file], then an atomic rename over it, so a failed write never leaves half a file. */
    fun writeAtomic(file: File, bytes: ByteArray) {
        val tmp = File(file.parentFile, "." + file.name + ".bb-tmp")
        try {
            tmp.writeBytes(bytes)
            try {
                java.nio.file.Files.move(
                    tmp.toPath(), file.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            tmp.delete()
        }
    }

    /** Strict UTF-8 decode; null when the bytes are not valid text. */
    fun decode(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }

    fun looksBinary(bytes: ByteArray): Boolean {
        val n = minOf(bytes.size, 8192)
        for (i in 0 until n) if (bytes[i] == 0.toByte()) return true
        return false
    }

    /** Lines of [text] split on \n; a trailing newline does not add an empty last line. */
    fun lines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val parts = text.split('\n')
        return if (text.endsWith('\n')) parts.dropLast(1) else parts
    }

    class Range(val text: String, val totalLines: Int, val truncated: Boolean)

    /** Lines [offset] (1-based) to offset+limit-1, line breaks kept; an offset past the end gives "". */
    fun range(text: String, offset: Int, limit: Int?): Range {
        val all = lines(text)
        val total = all.size
        val from = (offset - 1).coerceAtMost(total)
        val to = if (limit == null) total else (from.toLong() + limit).coerceAtMost(total.toLong()).toInt()
        val sb = StringBuilder()
        for (i in from until to) {
            sb.append(all[i])
            if (i < total - 1 || text.endsWith('\n')) sb.append('\n')
        }
        return Range(sb.toString(), total, to < total)
    }

    class RangeBytes(val bytes: ByteArray, val totalLines: Int, val truncated: Boolean)

    /**
     * Streaming form of [range]: lines [offset] (1-based) to offset+limit-1 of [input], line breaks kept. Only the
     * requested slice is held in memory; the rest of the file is counted with a byte scan for '\n' (up to [MAX_TEXT]
     * bytes). Null when the returned slice is not strict UTF-8 (lines outside the slice are not checked).
     */
    fun readRange(input: InputStream, offset: Int, limit: Int?): RangeBytes? {
        val last = if (limit == null) Long.MAX_VALUE else offset.toLong() + limit - 1
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var line = 1L
        var seen = 0L
        var lastByte = -1
        while (seen < MAX_TEXT) {
            val n = input.read(buf)
            if (n < 0) break
            val len = minOf(n.toLong(), MAX_TEXT - seen).toInt()
            seen += len
            var segStart = 0
            for (i in 0 until len) {
                if (buf[i] == NL) {
                    if (line >= offset && line <= last) out.write(buf, segStart, i + 1 - segStart)
                    line++
                    segStart = i + 1
                }
            }
            if (segStart < len && line >= offset && line <= last) out.write(buf, segStart, len - segStart)
            lastByte = buf[len - 1].toInt()
        }
        val total = if (seen == 0L) 0L else if (lastByte == NL.toInt()) line - 1 else line
        val collected = (minOf(last, total) - offset + 1).coerceAtLeast(0)
        val bytes = out.toByteArray()
        if (decode(bytes) == null) return null
        return RangeBytes(bytes, total.toInt(), collected > 0 && last < total)
    }

    private const val NL: Byte = 10

    sealed class Edit {
        class Done(val text: String, val replacements: Int) : Edit()
        class Fail(val message: String) : Edit()
    }

    fun edit(text: String, oldText: String, newText: String, replaceAll: Boolean): Edit {
        if (oldText.isEmpty()) return Edit.Fail("oldText must not be empty")
        var count = 0
        var at = text.indexOf(oldText)
        while (at >= 0) {
            count++
            at = text.indexOf(oldText, at + oldText.length)
        }
        if (count == 0) return Edit.Fail("oldText not found")
        if (count > 1 && !replaceAll) {
            return Edit.Fail("oldText found $count times; add surrounding text to make it unique or set replaceAll")
        }
        return Edit.Done(text.replace(oldText, newText), count)
    }

    /**
     * A glob over the path below the searched folder: `**` crosses folders, `*` and `?` stay in one name.
     * A pattern with no `/` matches the file name at any depth ("*.md" finds notes/a.md too).
     */
    fun globRegex(pattern: String): Regex {
        val p = pattern.trim().trimStart('/')
        val sb = StringBuilder()
        if (!p.contains('/')) sb.append("(?:.*/)?")
        var i = 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '*' && p.startsWith("**/", i) -> { sb.append("(?:.*/)?"); i += 3; continue }
                c == '*' && p.startsWith("**", i) -> { sb.append(".*"); i += 2; continue }
                c == '*' -> sb.append("[^/]*")
                c == '?' -> sb.append("[^/]")
                c == '{' -> {
                    val close = p.indexOf('}', i)
                    if (close > i) {
                        sb.append("(?:").append(p.substring(i + 1, close).split(',').joinToString("|") { Regex.escape(it) }).append(')')
                        i = close
                    } else sb.append(Regex.escape("{"))
                }
                else -> sb.append(Regex.escape(c.toString()))
            }
            i++
        }
        return Regex(sb.toString())
    }

    class Walked(val node: FsNode, val rel: String)

    /** Folders a walk skips unless `hidden` is set: dot-folders (.git, .cache) and node_modules. */
    fun isHiddenDir(name: String): Boolean = name.startsWith(".") || name == "node_modules"

    /**
     * Every file under [root] (or [root] itself when it is a file), with its path below the root. Bounded. Folders
     * under the root that [isHiddenDir] names are not entered unless [hidden]; [root] itself is always walked.
     */
    fun walk(root: FsNode, deadline: Long = Long.MAX_VALUE, hidden: Boolean = false, visit: (Walked) -> Boolean): Boolean {
        var seen = 0
        fun go(n: FsNode, rel: String, depth: Int): Boolean {
            if (++seen > MAX_NODES || System.currentTimeMillis() > deadline) return false
            if (!n.isDir) return visit(Walked(n, rel))
            if (depth >= MAX_DEPTH) return true
            for (c in n.children()) {
                if (!hidden && isHiddenDir(c.name) && c.isDir) continue
                if (!go(c, if (rel.isEmpty()) c.name else rel + "/" + c.name, depth + 1)) return false
            }
            return true
        }
        return go(root, if (root.isDir) "" else root.name, 0)
    }

    class GlobResult(val paths: List<String>, val truncated: Boolean)

    fun glob(root: FsNode, pattern: String, maxResults: Int, hidden: Boolean = false): GlobResult {
        val re = globRegex(pattern)
        val hits = ArrayList<Pair<String, Long>>()
        val done = walk(root, hidden = hidden) { w ->
            if (re.matches(w.rel)) {
                hits.add(w.node.path to w.node.lastModified)
            }
            true
        }
        val sorted = hits.sortedByDescending { it.second }
        return GlobResult(sorted.take(maxResults).map { it.first }, !done || sorted.size > maxResults)
    }

    class Match(val path: String, val line: Int, val text: String, val before: List<String>, val after: List<String>)
    class GrepResult(val matches: List<Match>, val truncated: Boolean)

    class GrepOptions(
        val pattern: String,
        val regex: Boolean = true,
        val ignoreCase: Boolean = false,
        val glob: String? = null,
        val maxResults: Int = GREP_DEFAULT,
        val context: Int = 0,
        val hidden: Boolean = false,
    )

    /** Aborts a regex that runs past its deadline (catastrophic backtracking). */
    private class Deadline(var s: CharSequence, var until: Long) : CharSequence {
        override val length get() = s.length
        override fun get(index: Int): Char {
            if ((index and 0xFF) == 0 && System.currentTimeMillis() > until) throw RegexTimeout()
            return s[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = s.subSequence(startIndex, endIndex)
        override fun toString() = s.toString()
    }

    class RegexTimeout : RuntimeException()

    /** Null with a message when the pattern is unusable. */
    fun compile(opts: GrepOptions): Pair<Regex?, String?> {
        if (opts.pattern.isEmpty()) return null to "pattern must not be empty"
        if (opts.pattern.length > PATTERN_MAX) return null to "pattern longer than $PATTERN_MAX characters"
        val flags = if (opts.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        return try {
            Regex(if (opts.regex) opts.pattern else Regex.escape(opts.pattern), flags) to null
        } catch (e: Exception) {
            null to "invalid regex: ${e.message?.lineSequence()?.firstOrNull()}"
        }
    }

    private const val LONG_LINE = 4096
    private const val CLOCK_EVERY = 256

    private class Pending(val after: ArrayList<String>, var left: Int)

    /** How one file's scan ended: not text (drop its matches), finished, or the search must stop (keep its matches). */
    private enum class Scan { SKIP, DONE, STOP }

    /**
     * Streams each file line by line (the file is never held whole): a small ring buffer gives the lines before a
     * match, and matches wait in [Pending] for their lines after. One [Deadline] wrapper is reused for every line, the
     * wall clock is read every [CLOCK_EVERY] lines, and a literal pattern on a short line skips the wrapper (a literal
     * cannot backtrack; a regex on a short line still gets the wrapper because it can).
     */
    fun grep(root: FsNode, opts: GrepOptions, re: Regex): GrepResult {
        val globRe = opts.glob?.takeIf { it.isNotBlank() }?.let { globRegex(it) }
        val out = ArrayList<Match>()
        var truncated = false
        val deadline = System.currentTimeMillis() + GREP_TIMEOUT_MS
        val guard = Deadline("", 0)
        var clock = System.currentTimeMillis()
        var lineTick = 0
        val literal = !opts.regex

        fun scan(n: FsNode, input: InputStream, local: ArrayList<Match>): Scan {
            val buffered = BufferedInputStream(LimitedInput(input, GREP_FILE_MAX.toLong()), 16 * 1024)
            buffered.mark(8192)
            val head = ByteArray(8192)
            var got = 0
            while (got < head.size) {
                val r = buffered.read(head, got, head.size - got)
                if (r < 0) break
                got += r
            }
            for (i in 0 until got) if (head[i] == 0.toByte()) return Scan.SKIP
            buffered.reset()
            val reader = InputStreamReader(
                buffered,
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT),
            )
            val ring = ArrayDeque<String>()
            val pending = ArrayList<Pending>()
            var lineNo = 0
            var capped = false

            // false = stop reading this file.
            fun handle(line: String): Boolean {
                lineNo++
                if (pending.isNotEmpty()) {
                    val t = line.take(LINE_TEXT_MAX)
                    val it = pending.iterator()
                    while (it.hasNext()) {
                        val p = it.next()
                        p.after.add(t)
                        if (--p.left == 0) it.remove()
                    }
                }
                if (capped) return pending.isNotEmpty()
                if ((++lineTick and (CLOCK_EVERY - 1)) == 0) {
                    clock = System.currentTimeMillis()
                    if (clock > deadline) { truncated = true; return false }
                }
                val hit = try {
                    if (literal && line.length < LONG_LINE) re.containsMatchIn(line)
                    else {
                        if (line.length >= LONG_LINE) clock = System.currentTimeMillis()
                        guard.s = line
                        guard.until = clock + LINE_REGEX_TIMEOUT_MS
                        re.containsMatchIn(guard)
                    }
                } catch (_: RegexTimeout) {
                    truncated = true
                    return false
                }
                if (hit) {
                    if (out.size + local.size >= opts.maxResults) {
                        truncated = true
                        capped = true
                        if (pending.isEmpty()) return false
                    } else {
                        val after = ArrayList<String>()
                        local.add(Match(n.path, lineNo, line.take(LINE_TEXT_MAX), ring.toList(), after))
                        if (opts.context > 0) pending.add(Pending(after, opts.context))
                    }
                }
                if (opts.context > 0) {
                    ring.addLast(line.take(LINE_TEXT_MAX))
                    if (ring.size > opts.context) ring.removeFirst()
                }
                return true
            }

            try {
                val cb = CharArray(8192)
                val sb = StringBuilder()
                while (true) {
                    val c = reader.read(cb)
                    if (c < 0) break
                    var s = 0
                    for (i in 0 until c) {
                        if (cb[i] == '\n') {
                            sb.append(cb, s, i - s)
                            val l = sb.toString()
                            sb.setLength(0)
                            s = i + 1
                            if (!handle(l)) return Scan.STOP
                        }
                    }
                    sb.append(cb, s, c - s)
                }
                if (sb.isNotEmpty() && !handle(sb.toString())) return Scan.STOP
            } catch (_: CharacterCodingException) {
                return Scan.SKIP
            } catch (_: IOException) {
                return Scan.SKIP
            }
            return if (capped || truncated) Scan.STOP else Scan.DONE
        }

        val done = walk(root, deadline, opts.hidden) { w ->
            if (globRe != null && !globRe.matches(w.rel)) return@walk true
            val n = w.node
            if (n.size > GREP_FILE_MAX) return@walk true
            val input = n.open() ?: return@walk true
            val local = ArrayList<Match>()
            val status = input.use { scan(n, it, local) }
            if (status != Scan.SKIP) out.addAll(local)
            status != Scan.STOP
        }
        if (!done) truncated = true
        return GrepResult(out, truncated)
    }

    /** At most [max] bytes of [src]: a file that grew past its listed size is cut the way a 2 MB read was. */
    private class LimitedInput(private val src: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left <= 0) return -1
            val b = src.read()
            if (b >= 0) left--
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = src.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
    }
}
