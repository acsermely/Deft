package app.barebone.bridge.develop

import java.io.File
import java.nio.file.Files

/**
 * Confinement of everything the `develop` methods touch. A path is a relative, normalised name inside one workspace:
 * no `..`, no absolute path, no drive letter, no backslash, no dot-file, no NUL. The launcher's own file rules
 * (lowercase names, allowed types, `_barebone/` reserved) come on top ([app.barebone.bridge.HostDevelop.checkPath]).
 */
object DevelopPaths {
    const val MAX_PATH = 512
    const val MAX_DEPTH = 8

    /** The normalised form of [raw] (`a/b.js`), or [IllegalArgumentException] with a message the page can show. */
    fun normalize(raw: String): String {
        if (raw.length > MAX_PATH) throw IllegalArgumentException("path is longer than $MAX_PATH characters")
        if ('\u0000' in raw) throw IllegalArgumentException("invalid path")
        val t = raw.trim().replace('\\', '/')
        if (t.isEmpty() || t == ".") throw IllegalArgumentException("path is required")
        if (t.startsWith("/")) throw IllegalArgumentException("path must be relative to the app folder")
        if (t.contains(':')) throw IllegalArgumentException("invalid path")
        val parts = t.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) throw IllegalArgumentException("path is required")
        if (parts.size > MAX_DEPTH) throw IllegalArgumentException("path deeper than $MAX_DEPTH segments")
        for (p in parts) {
            if (p == "." || p == "..") throw IllegalArgumentException("invalid path")
            if (p.startsWith(".")) throw IllegalArgumentException("dotfiles are not allowed: $p")
        }
        return parts.joinToString("/")
    }

    /**
     * [normalized] below [root], or an error when it would leave it (a symlink included): the file is resolved and must
     * stay under the resolved root, and no part of the way there may be a symlink.
     */
    fun resolveInside(root: File, normalized: String): File {
        val base = root.canonicalFile
        val file = File(base, normalized)
        var cur: File? = file
        while (cur != null && cur != base) {
            if (Files.isSymbolicLink(cur.toPath())) throw IllegalArgumentException("path leaves the app folder")
            cur = cur.parentFile
        }
        val real = file.canonicalFile
        if (!real.path.startsWith(base.path + File.separator)) throw IllegalArgumentException("path leaves the app folder")
        return real
    }
}
