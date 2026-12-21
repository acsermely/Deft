package app.barebone.bridge.develop

import app.barebone.bridge.files.FsNode
import java.io.File
import java.io.InputStream

/** The merged (live plus staged) files as a [FsNode] tree, so the files module's search and glob run on them unchanged. */
class DevelopTree private constructor(
    override val name: String,
    override val path: String,
    private val file: File?,
    private val kids: MutableMap<String, DevelopTree>,
) : FsNode {
    override val isDir: Boolean get() = file == null
    override val size: Long get() = file?.length() ?: 0
    override val lastModified: Long get() = file?.lastModified() ?: 0
    override fun children(): List<FsNode> = kids.values.sortedBy { it.name }
    override fun open(): InputStream? = file?.let { runCatching { it.inputStream() }.getOrNull() }

    companion object {
        fun of(entries: Collection<DevelopStaging.Entry>): FsNode {
            val root = DevelopTree("", "", null, linkedMapOf())
            for (e in entries) {
                var cur = root
                val parts = e.rel.split('/')
                for ((i, part) in parts.withIndex()) {
                    val rel = parts.take(i + 1).joinToString("/")
                    cur = if (i == parts.lastIndex) {
                        DevelopTree(part, rel, e.file, linkedMapOf()).also { cur.kids[part] = it }
                    } else {
                        cur.kids.getOrPut(part) { DevelopTree(part, rel, null, linkedMapOf()) }
                    }
                }
            }
            return root
        }
    }
}
