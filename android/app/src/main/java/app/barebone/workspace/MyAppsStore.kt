package app.barebone.workspace

import android.content.Context
import app.barebone.catalog.Capability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class MyAppsStore(private val context: Context) {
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
              <link rel="modulepreload" href="/_barebone/v1/dom.js" />
              <link rel="modulepreload" href="/_barebone/v1/core.js" />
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

    /**
     * Deletes the project folder of [slug]. Grants, consent rows and the WebView profile go with
     * [app.barebone.data.AppRepository.uninstall].
     */
    fun deleteProject(slug: String): Unit = synchronized(storeLock) {
        val clean = requireSlug(slug)
        val dir = projectDir(clean)
        if (!dir.exists()) throw IllegalArgumentException("unknown app $clean")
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
        )
    }

    /** The files of an app changed: an open window of that app reloads. */
    fun bumpPreview() {
        _previewRevision.value = _previewRevision.value + 1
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
)
