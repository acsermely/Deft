package app.barebone.workspace

import android.content.Context
import app.barebone.registry.InstallGate
import app.barebone.catalog.Capability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class MyAppsStore(private val context: Context) {
    private val currentFile = File(context.filesDir, "config/myapp.current")
    private val _currentSlug = MutableStateFlow(readCurrent())
    val currentSlug: StateFlow<String?> = _currentSlug.asStateFlow()
    private val _previewRevision = MutableStateFlow(0)
    val previewRevision: StateFlow<Int> = _previewRevision.asStateFlow()

    fun root(): File = WorkspaceDirs.localRoot(context)

    fun projectDir(slug: String): File = File(root(), requireSlug(slug)).canonicalFile

    fun hasProject(slug: String): Boolean =
        runCatching { File(projectDir(slug), "manifest.json").isFile }.getOrDefault(false)

    fun listProjects(): List<ProjectInfo> {
        val dir = root()
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isDirectory && SLUG.matches(it.name) && File(it, "manifest.json").isFile }
            ?.map { folder ->
                val slug = folder.name
                val name = runCatching { readManifest(slug).name }.getOrNull() ?: slug
                ProjectInfo(slug = slug, name = name, dir = folder)
            }
            ?.sortedBy { it.slug }
            .orEmpty()
    }

    fun create(slug: String): ProjectInfo {
        val clean = requireSlug(slug)
        val dir = projectDir(clean)
        if (dir.exists()) throw IllegalArgumentException("app $clean already exists")
        if (!dir.mkdirs()) throw IllegalStateException("could not create ${dir.path}")
        File(dir, "manifest.json").writeText(
            """
            {
              "barebone": 1,
              "id": "$clean",
              "name": "$clean",
              "version": "0.1.0",
              "profile": "myapp",
              "start_url": "./index.html",
              "capabilities": []
            }
            """.trimIndent() + "\n",
        )
        File(dir, "index.html").writeText(
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
              <title>$clean</title>
              <link rel="stylesheet" href="/_barebone/v1/base.css" />
              <link rel="stylesheet" href="/_barebone/v1/tokens.css" />
              <link rel="stylesheet" href="/_barebone/v1/components.css" />
              <link rel="stylesheet" href="/_barebone/v1/theme.css" />
              <link rel="stylesheet" href="./app.css" />
              <script type="module" src="./main.js"></script>
            </head>
            <body>
              <!-- app root -->
              <div id="app"></div>
            </body>
            </html>
            """.trimIndent() + "\n",
        )
        File(dir, "app.css").writeText(
            """
            /* page layout — keep clear of notch, camera cutout, and home indicator */
            :root {
              font-family: system-ui, sans-serif;
            }
            html {
              height: 100%;
            }
            body {
              margin: 0;
              min-height: 100dvh;
              box-sizing: border-box;
              padding-top: env(safe-area-inset-top, 0px);
              padding-right: env(safe-area-inset-right, 0px);
              padding-bottom: env(safe-area-inset-bottom, 0px);
              padding-left: env(safe-area-inset-left, 0px);
            }
            #app {
              padding: 1rem;
              box-sizing: border-box;
            }
            """.trimIndent() + "\n",
        )
        File(dir, "main.js").writeText(
            """
            import { html, render } from '/_barebone/v1/dom.js';
            const root = document.getElementById('app');
            render(root, html`<main class="bb-stack"><h1>$clean</h1><p>Edit this app from the launcher agent.</p></main>`);
            """.trimIndent() + "\n",
        )
        return ProjectInfo(slug = clean, name = clean, dir = dir)
    }

    fun open(slug: String) {
        val clean = requireSlug(slug)
        val dir = projectDir(clean)
        if (!File(dir, "manifest.json").isFile) throw IllegalArgumentException("unknown app $clean")
        currentFile.parentFile?.mkdirs()
        currentFile.writeText(clean)
        _currentSlug.value = clean
    }

    fun close() {
        if (currentFile.exists()) currentFile.delete()
        _currentSlug.value = null
    }

    /**
     * Deletes the project folder of [slug]. Grants, consent rows and the WebView profile go with
     * [app.barebone.data.AppRepository.uninstall].
     */
    fun deleteProject(slug: String): Unit = synchronized(storeLock) {
        val clean = requireSlug(slug)
        val dir = projectDir(clean)
        if (!dir.exists()) throw IllegalArgumentException("unknown app $clean")
        if (_currentSlug.value == clean) close()
        if (!dir.deleteRecursively()) throw IllegalStateException("could not delete ${dir.path}")
    }

    fun readManifest(slug: String): ParsedManifest = parseManifestFile(File(projectDir(slug), "manifest.json"))

    /** What the app is made of: the files of its project folder. */
    fun tree(slug: String): AppTree = AppTree(projectDir(slug))

    private fun parseManifestFile(file: File): ParsedManifest {
        if (!file.isFile) throw IllegalArgumentException("missing manifest.json")
        val raw = file.readText()
        val parsed = runCatching { app.barebone.registry.BareboneManifestParser.parse(raw) }.getOrElse { err ->
            throw IllegalArgumentException(err.message ?: "manifest.json must use catalog capability ids")
        }
        return ParsedManifest(
            name = parsed.name,
            startUrlRel = parsed.startUrl,
            capabilities = parsed.capabilities.map { it.first },
            widget = parsed.widget,
        )
    }

    fun resolve(relative: String, slug: String): File {
        val root = projectDir(slug)
        val clean = relative.trim().trimStart('/')
        if (clean.isEmpty() || clean == ".") return root
        val rel = BarebonePaths.parse(clean)
        val file = File(root, rel.normalized).canonicalFile
        if (!file.path.startsWith(root.path)) throw IllegalArgumentException("path escapes workspace")
        return file
    }

    fun list(relative: String, slug: String): String {
        val dir = resolve(relative.ifBlank { "." }, slug)
        if (!dir.isDirectory) throw IllegalArgumentException("not a directory")
        val base = dir.canonicalFile
        val rows = mutableListOf<String>()
        base.walkTopDown().forEach { file ->
            if (file.canonicalFile == base) return@forEach
            val rel = file.relativeTo(base).path.replace('\\', '/')
            if (rel.isEmpty()) return@forEach
            rows += if (file.isDirectory) {
                "$rel/"
            } else {
                "$rel  ${file.length()}"
            }
        }
        rows.sort()
        if (rows.isEmpty()) return "empty"
        val cap = WorkspaceFiles.LIST_MAX_ENTRIES
        return if (rows.size <= cap) {
            rows.joinToString("\n")
        } else {
            rows.take(cap).joinToString("\n") + "\n… truncated (${rows.size - cap} more)"
        }
    }

    fun read(relative: String, slug: String): String {
        val file = resolve(relative, slug)
        if (!file.isFile) throw IllegalArgumentException("not a file")
        if (file.length() > MAX_BYTES) throw IllegalArgumentException("file too large")
        return file.readText()
    }

    fun write(relative: String, content: String, slug: String) {
        val rel = BarebonePaths.parse(relative)
        // Play build: the agent (or anything else) may not give an app a capability only Barebone Full has.
        if (rel.normalized == "manifest.json") InstallGate.require(content, slug)
        val file = resolve(rel.normalized, slug)
        val adding = !file.isFile
        BarebonePaths.requireFileBudget(BarebonePaths.countFiles(projectDir(slug)), adding)
        val bytes = content.toByteArray(Charsets.UTF_8)
        BarebonePaths.requireContentSize(rel, bytes.size.toLong())
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        bumpPreview()
        manifestWritten(rel.normalized, slug)
    }

    /** A new manifest may add, change or drop the app's `periodic:N` trigger or `handles`. */
    private fun manifestWritten(normalized: String, slug: String) {
        if (normalized == "manifest.json") {
            app.barebone.background.PeriodicTriggers.syncSlugSoon(context, slug)
            // `handles` may have changed.
            app.barebone.ui.handlers.HandlerAliases.syncSoon(context)
        }
    }

    fun edit(relative: String, old: String, new: String, slug: String) {
        if (old.isEmpty()) throw IllegalArgumentException("old_string required")
        val file = resolve(relative, slug)
        if (!file.isFile) throw IllegalArgumentException("not a file")
        val text = file.readText()
        val first = text.indexOf(old)
        if (first < 0) {
            throw IllegalArgumentException(
                "old_string not found in $relative (${text.length}B). Copy the snippet from files.read/grep exactly; shorter unique blocks work better.",
            )
        }
        val second = text.indexOf(old, first + old.length)
        if (second >= 0) {
            throw IllegalArgumentException(
                "old_string matches more than once in $relative. Add surrounding lines so it matches once.",
            )
        }
        val next = text.replaceFirst(old, new)
        val rel = BarebonePaths.parse(relative)
        BarebonePaths.requireContentSize(rel, next.toByteArray(Charsets.UTF_8).size.toLong())
        if (rel.normalized == "manifest.json") InstallGate.require(next, slug)
        file.writeText(next)
        bumpPreview()
    }

    fun delete(relative: String, slug: String) {
        val file = resolve(relative, slug)
        val root = projectDir(slug)
        if (file.canonicalFile == root) throw IllegalArgumentException("cannot delete workspace root")
        if (!file.exists()) throw IllegalArgumentException("not found")
        if (file.isDirectory) {
            if (file.listFiles()?.isNotEmpty() == true) throw IllegalArgumentException("directory not empty")
            if (!file.delete()) throw IllegalStateException("delete failed")
        } else if (!file.delete()) {
            throw IllegalStateException("delete failed")
        }
        bumpPreview()
    }

    fun bumpPreview() {
        _previewRevision.value = _previewRevision.value + 1
    }

    fun grep(pattern: String, glob: String?, context: Int = WorkspaceFiles.GREP_DEFAULT_CONTEXT, slug: String): String {
        val ctx = context.coerceIn(0, WorkspaceFiles.GREP_MAX_CONTEXT)
        val (regex, literal) = WorkspaceFiles.compileGrep(pattern)
        val root = projectDir(slug)
        val blocks = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        var extra = 0
        walk(root, glob) { rel, file ->
            if (!file.isFile) return@walk
            if (file.length() > MAX_BYTES) {
                skipped += "skipped too large: $rel (${WorkspaceFiles.formatSize(file.length())})"
                return@walk
            }
            val lines = runCatching { file.readText().split('\n') }.getOrNull() ?: return@walk
            lines.forEachIndexed { i, line ->
                if (!regex.matcher(line).find()) return@forEachIndexed
                if (blocks.size >= WorkspaceFiles.GREP_MAX_HITS) {
                    extra++
                    return@forEachIndexed
                }
                blocks += WorkspaceFiles.grepHitBlock(rel, lines, i, ctx)
            }
        }
        val body = when {
            blocks.isEmpty() -> "no matches"
            ctx > 0 -> blocks.joinToString("\n--\n")
            else -> blocks.joinToString("\n")
        }
        val footer = buildList {
            if (literal) add("[treated as literal: invalid regex]")
            if (extra > 0) add("… $extra more matches. Narrow pattern or glob.")
            addAll(skipped)
        }
        return if (footer.isEmpty()) body else body + "\n" + footer.joinToString("\n")
    }

    fun glob(pattern: String, slug: String): String {
        val out = mutableListOf<String>()
        walk(projectDir(slug), pattern) { rel, file ->
            if (file.isFile) out += rel
        }
        return out.sorted().joinToString("\n").ifBlank { "no files" }
    }

    private fun walk(root: File, glob: String?, each: (rel: String, file: File) -> Unit) {
        root.walkTopDown().forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            if (rel == "." || rel.isEmpty()) return@forEach
            if (glob != null && !WorkspaceFiles.globMatches(rel, glob)) return@forEach
            each(rel, file)
        }
    }

    private fun readCurrent(): String? {
        if (!currentFile.isFile) return null
        val slug = currentFile.readText().trim()
        return slug.takeIf { SLUG.matches(it) && File(projectDir(it), "manifest.json").isFile }
    }

    companion object {
        const val ID_PREFIX = "myapp:"
        const val HOST_SUFFIX = ".app.barebone.internal"
        private val SLUG = Regex("^[a-z0-9-]{1,40}$")

        /** Held while a project folder is deleted. */
        private val storeLock = Any()
        private val RESERVED = setOf("home", "home-canvas")
        val MAX_BYTES: Long get() = BarebonePaths.active.maxTextBytes

        fun requireSlug(raw: String): String {
            val slug = raw.trim().lowercase()
            if (!SLUG.matches(slug)) throw IllegalArgumentException("slug must be 1-40 chars [a-z0-9-]")
            if (slug in RESERVED) throw IllegalArgumentException("slug '$slug' is reserved")
            return slug
        }

        fun webAppId(slug: String): String = ID_PREFIX + requireSlug(slug)

        /** Origin of a slug-named app (its id is the slug). */
        fun origin(slug: String): String = "https://${requireSlug(slug)}$HOST_SUFFIX"

        fun originFor(originId: String): String = "https://$originId$HOST_SUFFIX"

        fun startUrl(slug: String): String = origin(slug) + "/"

        fun manifestUrl(slug: String): String = origin(slug) + "/manifest.json"

        fun slugFromHost(host: String?): String? {
            val h = host?.lowercase() ?: return null
            if (!h.endsWith(HOST_SUFFIX)) return null
            return h.removeSuffix(HOST_SUFFIX).takeIf { SLUG.matches(it) }
        }
    }
}

data class ProjectInfo(
    val slug: String,
    val name: String,
    val dir: File,
)

data class ParsedManifest(
    val name: String,
    val startUrlRel: String,
    val capabilities: List<Capability>,
    /** The declared widget page and sizes; null when the app has no widget. */
    val widget: app.barebone.registry.BareboneWidget? = null,
)
