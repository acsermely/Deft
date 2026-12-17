package app.barebone.workspace

import java.io.File

/**
 * The files an app consists of, read from its folder. The host, the agent preview, the verifier and lint all read
 * through it, so they agree on what is served: directories resolve to their `index.html`, and nothing outside the
 * folder resolves.
 */
class AppTree(val base: File) {
    private val baseRoot = base.canonicalFile

    /** The file served for [relative], or null. Directories resolve to their `index.html`. */
    fun resolve(relative: String): File? {
        val rel = relative.replace('\\', '/').trimStart('/')
        var file = inside(baseRoot, rel) ?: return null
        if (file.isDirectory) {
            val index = if (rel.isEmpty()) "index.html" else "${rel.trimEnd('/')}/index.html"
            file = inside(baseRoot, index) ?: return null
        }
        return file.takeIf { it.isFile }
    }

    fun manifestFile(): File = File(baseRoot, "manifest.json")

    /** Every file, keyed by its app-relative path. */
    fun files(): Map<String, File> {
        val out = sortedMapOf<String, File>()
        if (!baseRoot.isDirectory) return out
        baseRoot.walkTopDown().filter { it.isFile }.forEach { f ->
            out[baseRoot.toPath().relativize(f.toPath()).toString().replace('\\', '/')] = f
        }
        return out
    }

    private fun inside(root: File, rel: String): File? {
        val file = File(root, rel).canonicalFile
        return file.takeIf { it.toPath().startsWith(root.toPath()) }
    }
}
