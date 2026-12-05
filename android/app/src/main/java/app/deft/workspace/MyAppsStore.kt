package app.deft.workspace

import android.content.Context
import app.deft.catalog.Capability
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

    fun root(): File = StorageMigration.localRoot(context)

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
              "deft": 1,
              "id": "$clean",
              "name": "$clean",
              "version": "0.1.0",
              "profile": "myapp",
              "start_url": "./index.html",
              "capabilities": [],
              "network": []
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
              <link rel="stylesheet" href="/_deft/v1/base.css" />
              <link rel="stylesheet" href="/_deft/v1/tokens.css" />
              <link rel="stylesheet" href="/_deft/v1/components.css" />
              <link rel="stylesheet" href="/_deft/v1/theme.css" />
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
            import { html, render } from '/_deft/v1/dom.js';
            const root = document.getElementById('app');
            render(root, html`<main class="deft-stack"><h1>$clean</h1><p>Edit this app from the launcher agent.</p></main>`);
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

    /** Public key text pinned when this folder was installed from a signed site, or null. */
    fun pinnedKey(slug: String): String? =
        File(context.filesDir, "deft/keys/${requireSlug(slug)}.pub").takeIf { it.isFile }?.readText()

    /**
     * Site base (see [SiteDownload.normalizedBase], ending in `/`) this folder was installed from, or
     * null for a local app.
     */
    fun pinnedSite(slug: String): String? =
        File(context.filesDir, "deft/keys/${requireSlug(slug)}.site").takeIf { it.isFile }?.readText()?.trim()

    /**
     * Installed from a site (signed or not), as opposed to a local app the user or agent writes.
     * Edits to an installed app go to its overlay, so an update never overwrites them.
     * Apps installed before sites existed have a key and no site.
     */
    fun isInstalled(slug: String): Boolean = pinnedKey(slug) != null || pinnedSite(slug) != null

    /**
     * Deletes every per-app path for [slug]: project, overlay and its metadata,
     * pinned key, rollback copy and its key. Grants, consent rows and the WebView profile go with
     * [app.deft.data.AppRepository.uninstall].
     */
    fun deleteProject(slug: String): Unit = synchronized(storeLock) {
        val clean = requireSlug(slug)
        val dir = projectDir(clean)
        if (!dir.exists()) throw IllegalArgumentException("unknown app $clean")
        if (_currentSlug.value == clean) close()
        if (!dir.deleteRecursively()) throw IllegalStateException("could not delete ${dir.path}")
        val overlay = OverlayStore.dir(context, webAppId(clean))
        overlay.deleteRecursively()
        OverlayStore.metaFile(overlay).delete()
        File(context.filesDir, "deft/keys/$clean.pub").delete()
        File(context.filesDir, "deft/keys/$clean.site").delete()
        File(context.filesDir, "deft/keys/$clean.version").delete()
        File(context.filesDir, "deft/rollback/$clean").deleteRecursively()
        File(context.filesDir, "deft/rollback/$clean.pub").delete()
        File(context.filesDir, "deft/rollback/$clean.site").delete()
        File(context.filesDir, "deft/rollback/$clean.version").delete()
        runCatching { DepStore.sweep(context) }
    }

    fun readManifest(slug: String): ParsedManifest {
        val base = parseManifestFile(File(projectDir(slug), "manifest.json"))
        val overlayFile = File(OverlayStore.dir(context, webAppId(slug)), "manifest.json")
        if (!overlayFile.isFile) return base
        val extra = runCatching { parseManifestFile(overlayFile) }.getOrNull() ?: return base
        return base.copy(capabilities = (base.capabilities + extra.capabilities).distinct())
    }

    fun mutationRoot(slug: String): File = overlayDirIfPackaged(slug) ?: projectDir(slug)

    /** What the app is made of: base plus overlay, minus deletions. */
    fun tree(slug: String): MergedAppTree = MergedAppTree.of(context, projectDir(slug), webAppId(slug))

    private fun overlayDirIfPackaged(slug: String): File? {
        val clean = requireSlug(slug)
        if (!isInstalled(clean)) return null
        return OverlayStore.dir(context, webAppId(clean))
    }

    private fun parseManifestFile(file: File): ParsedManifest {
        if (!file.isFile) throw IllegalArgumentException("missing manifest.json")
        val raw = file.readText()
        val parsed = runCatching { app.deft.registry.DeftManifestParser.parse(raw) }.getOrElse { err ->
            throw IllegalArgumentException(err.message ?: "manifest.json must use catalog capability ids")
        }
        return ParsedManifest(
            name = parsed.name,
            startUrlRel = parsed.startUrl,
            capabilities = parsed.capabilities.map { it.first },
            network = parsed.network,
            widget = parsed.widget,
        )
    }

    fun resolve(relative: String, slug: String): File {
        val root = projectDir(slug)
        val clean = relative.trim().trimStart('/')
        if (clean.isEmpty() || clean == ".") return root
        val rel = DeftPaths.parse(clean)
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
        val overlay = overlayDirIfPackaged(slug)
        if (overlay != null) {
            val rel = DeftPaths.parse(relative).normalized
            if (rel in OverlayStore.deleted(overlay)) throw IllegalArgumentException("not a file")
            val over = File(overlay, rel)
            if (over.isFile) {
                if (over.length() > MAX_BYTES) throw IllegalArgumentException("file too large")
                return over.readText()
            }
        }
        val file = resolve(relative, slug)
        if (!file.isFile) throw IllegalArgumentException("not a file")
        if (file.length() > MAX_BYTES) throw IllegalArgumentException("file too large")
        return file.readText()
    }

    fun write(relative: String, content: String, slug: String) {
        val rel = DeftPaths.parse(relative)
        val overlay = overlayDirIfPackaged(slug)
        if (overlay != null) {
            val bytes = content.toByteArray(Charsets.UTF_8)
            DeftPaths.requireContentSize(rel, bytes.size.toLong())
            val prior = OverlayStore.read(overlay).files[rel.normalized]
            val baseHash = if (prior != null) {
                prior.baseSha256
            } else {
                val base = File(projectDir(slug), rel.normalized)
                if (base.isFile) OverlayStore.sha256(base) else null
            }
            OverlayStore.writeFile(overlay, rel.normalized, bytes, baseHash, "")
            bumpPreview()
            manifestWritten(rel.normalized, slug)
            return
        }
        val file = resolve(rel.normalized, slug)
        val adding = !file.isFile
        DeftPaths.requireFileBudget(DeftPaths.countFiles(projectDir(slug)), adding)
        val bytes = content.toByteArray(Charsets.UTF_8)
        DeftPaths.requireContentSize(rel, bytes.size.toLong())
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        bumpPreview()
        manifestWritten(rel.normalized, slug)
    }

    /** A new manifest may add, change or drop the app's `periodic:N` trigger or `handles`. */
    private fun manifestWritten(normalized: String, slug: String) {
        if (normalized == "manifest.json") {
            app.deft.background.PeriodicTriggers.syncSlugSoon(context, slug)
            // `handles` may have changed.
            app.deft.ui.handlers.HandlerAliases.syncSoon(context)
        }
    }

    /**
     * Copies the app, with any edits made on top of an installed one, to `Documents/deft-export/<slug>`
     * (or `<slug>-2`, `-3`… when that folder exists), for copying to a computer. It is not under
     * `Documents/myapps`, so the agent panel's folder picker never offers it as an app to import.
     * Needs All files access. Returns the folder.
     */
    // DEVICE-UNCHECKED (export): Export folder writes Documents/deft-export/<slug> with All files access on, and the agent panel picker does not list it
    fun exportFolder(slug: String): File {
        val clean = requireSlug(slug)
        if (!hasProject(clean)) throw IllegalArgumentException("unknown app $clean")
        if (!StorageMigration.canReadShared()) throw IllegalStateException("Turn on All files access for Deft")
        val root = StorageMigration.exportRoot()
        root.mkdirs()
        // Copy into a hidden temp folder and rename at the end, so a failed copy never leaves a
        // half-written `<slug>` folder that the next export would then skip over as "taken".
        val tmp = File(root, ".$clean-tmp-${System.nanoTime()}")
        try {
            for ((rel, src) in tree(clean).files()) {
                // Overlay bookkeeping is not part of the app.
                if (runCatching { DeftPaths.parse(rel) }.isFailure) continue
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

    /**
     * A site that passed the checks that need no big download: the listing, manifest and pin rules.
     * [previousKey], [previousSite] and [previousVersion] are the pins [MyAppsStore.prepareInstall]
     * saw; [MyAppsStore.commitInstall] refuses to run if they changed while the sheet was open.
     */
    class PreparedInstall internal constructor(
        val slug: String,
        val verified: DeftPackage.Verified,
        /** The normalized site base the files came from. */
        val site: String,
        internal val previousKey: String?,
        internal val previousSite: String?,
        internal val previousVersion: String?,
    ) {
        /** An update of an app installed from a site before, not a first install. */
        val update: Boolean get() = previousKey != null || previousSite != null
    }

    /**
     * Bytes an update of [slug] holds on disk besides the new files: the installed project (it is copied
     * into the new rollback backup) and the old rollback backup (kept until the new one is built).
     * Zero for a slug that isn't an app installed from a site, since an install over it is refused anyway.
     */
    fun installedFootprint(slug: String): Long {
        val clean = requireSlug(slug)
        if (!isInstalled(clean)) return 0
        fun size(f: File) = f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return size(projectDir(clean)) + size(File(context.filesDir, "deft/rollback/$clean"))
    }

    /**
     * Restores an app whose swap the process died in, and clears stale downloads. Run once at startup
     * (see [DeftPackage.recoverRetired]).
     */
    // DEVICE-UNCHECKED (install): kill the app between the two renames of an update (needs a debugger or a slow disk) and check the old version is back after the next launch
    fun recoverInterruptedInstalls() {
        val stagingRoot = File(context.filesDir, "deft/staging")
        val restored = synchronized(storeLock) { DeftPackage.recoverRetired(stagingRoot, root()) }
        DeftPackage.deleteStaleDownloads(stagingRoot)
        if (restored.isNotEmpty()) bumpPreview()
    }

    /** The folder name an app id installs under. */
    fun slugFor(appId: String): String =
        requireSlug(appId.lowercase().replace(Regex("[^a-z0-9-]"), "").take(40).ifBlank { "app" })

    /**
     * Who may install over what. The first install pins the site (its normalized base, see
     * [SiteDownload.normalizedBase]) and its key when the file list is signed. A signed app's updates
     * must carry the same key; they may then come from another site (the key proves the author),
     * which is re-pinned. An unsigned app's updates must come from the pinned site, and a signature
     * seen once is required from then on. Never a downgrade, and never over a local app. Writes nothing.
     * It runs before the app's files download, so a refused update costs no download.
     */
    fun prepareInstall(verified: DeftPackage.Verified, site: String): PreparedInstall {
        val slug = slugFor(verified.id)
        // The manifest parser already limits ids to folder-safe names; this guards against ever installing under another name.
        if (slug != verified.id) throw IllegalArgumentException("app id ${verified.id} can't be used as a folder name")
        val previousKey = pinnedKey(slug)
        val previousSite = pinnedSite(slug)
        val previousVersion = acceptedVersion(slug)
        requireNoLocalApp(slug, previousKey, previousSite)
        DeftPackage.requireSameKey(previousKey, verified.publicKey)
        if (previousKey == null && previousSite != null && previousSite != site) {
            throw IllegalArgumentException("app $slug was installed from $previousSite")
        }
        DeftPackage.requireNotDowngrade(previousVersion, verified.version)
        return PreparedInstall(slug, verified, site, previousKey, previousSite, previousVersion)
    }

    /** With no pin the folder must be free: an existing one is a local app, and swapping would delete it. */
    private fun requireNoLocalApp(slug: String, previousKey: String?, previousSite: String?) {
        val dir = projectDir(slug)
        if (previousKey == null && previousSite == null && dir.exists() && dir.list()?.isNotEmpty() == true) {
            throw IllegalArgumentException("app $slug already exists and was not installed from a site")
        }
    }

    /**
     * Swaps the downloaded, linted folder [staged] (under `filesDir/deft/staging`) into place. If anything
     * fails before the swap, the previous version is still the live one, byte for byte.
     *
     * Order matters. The pins decide whether a folder is an installed app or a local one, so they must
     * never lag behind the files: the new rollback copy is built first (the slow, failure-prone part),
     * then the final pin files are put in place, and only then is the folder swapped. If the swap fails
     * the old pins are written back. Once the swap has succeeded the install is done: nothing after it may
     * turn the result into an error, so the remaining work (replacing the rollback copy, sweeping, the
     * preview bump) only logs a failure. A crash in the middle leaves at worst new pins over old files,
     * which a retry of the same version accepts, never a live app without pins.
     *
     * The whole commit runs under [storeLock], so two install sheets can't both pass the pin re-check and
     * swap the same slug, and a rollback or delete can't run in the middle of one.
     */
    fun commitInstall(prepared: PreparedInstall, staged: File): String = synchronized(storeLock) {
        val slug = prepared.slug
        val verified = prepared.verified
        // The install sheet can stay open for a while; another install of this slug may land meanwhile.
        if (pinnedKey(slug) != prepared.previousKey || pinnedSite(slug) != prepared.previousSite ||
            acceptedVersion(slug) != prepared.previousVersion
        ) {
            throw IllegalArgumentException("the app changed while the install sheet was open; open the link again")
        }
        // A local app made while the sheet was open has no pin to compare, so check the folder itself.
        requireNoLocalApp(slug, prepared.previousKey, prepared.previousSite)
        val dir = projectDir(slug)
        val rollbackDir = File(context.filesDir, "deft/rollback")
        val keys = File(context.filesDir, "deft/keys")
        val tag = System.nanoTime()
        val newBackup = File(rollbackDir, ".$slug-new-$tag")
        val newPins = buildMap {
            verified.publicKey?.let { put("$slug.pub", it) }
            put("$slug.site", prepared.site)
            put("$slug.version", verified.version)
        }
        // What the pin files held before, to put back if the swap fails (null = the file did not exist).
        val oldPins = newPins.keys.associateWith { name -> File(keys, name).takeIf { it.isFile }?.readText() }
        var swapped = false
        try {
            DeftPackage.swapInto(staged, dir) {
                if (File(dir, "manifest.json").isFile) {
                    rollbackDir.mkdirs()
                    dir.copyRecursively(newBackup, overwrite = true)
                }
                keys.mkdirs()
                for ((name, text) in newPins) writePin(keys, name, text, tag)
            }
            swapped = true
        } finally {
            if (!swapped) {
                newBackup.deleteRecursively()
                for ((name, old) in oldPins) {
                    runCatching { if (old != null) writePin(keys, name, old, tag) else File(keys, name).delete() }
                }
            }
        }
        // From here the new version is live and pinned; whatever fails below is logged, not thrown.
        runCatching { replaceRollback(rollbackDir, slug, newBackup, prepared) }.onFailure {
            android.util.Log.w("MyAppsStore", "could not keep a rollback copy of $slug", it)
            runCatching { newBackup.deleteRecursively() }
            // Half a copy with mismatched pins is worse than none.
            runCatching { removeRollback(rollbackDir, slug) }
        }
        runCatching { DepStore.sweep(context) }
        runCatching { bumpPreview() }
        slug
    }

    /** A pin file written whole or not at all: to a temp file in [keys], then renamed over [name]. */
    private fun writePin(keys: File, name: String, text: String, tag: Long) {
        val tmp = File(keys, ".$name.$tag")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(File(keys, name))) {
                tmp.copyTo(File(keys, name), overwrite = true)
            }
        } finally {
            tmp.delete()
        }
    }

    private fun removeRollback(rollbackDir: File, slug: String) {
        File(rollbackDir, "$slug.pub").delete()
        File(rollbackDir, "$slug.site").delete()
        File(rollbackDir, "$slug.version").delete()
        File(rollbackDir, slug).deleteRecursively()
    }

    /** Makes [newBackup] (the folder as it was before the swap) the rollback copy, with the pins it had. */
    private fun replaceRollback(rollbackDir: File, slug: String, newBackup: File, prepared: PreparedInstall) {
        if (!newBackup.isDirectory) return
        // The old copy and its pins go first, so a failure from here on means "nothing to roll back", never a mismatched pair.
        removeRollback(rollbackDir, slug)
        if (!newBackup.renameTo(File(rollbackDir, slug))) {
            newBackup.deleteRecursively()
            return
        }
        prepared.previousKey?.let { File(rollbackDir, "$slug.pub").writeText(it) }
        prepared.previousSite?.let { File(rollbackDir, "$slug.site").writeText(it) }
        prepared.previousVersion?.let { File(rollbackDir, "$slug.version").writeText(it) }
    }

    /** Last version installed under the pinned key, or null for a first install. */
    fun acceptedVersion(slug: String): String? =
        File(context.filesDir, "deft/keys/${requireSlug(slug)}.version").takeIf { it.isFile }?.readText()?.trim()

    fun fork(slug: String, overlayAppId: String? = null): String {
        val clean = requireSlug(slug)
        val src = projectDir(clean)
        if (!File(src, "manifest.json").isFile) throw IllegalArgumentException("unknown app $clean")
        var destSlug = "$clean-fork"
        var n = 2
        while (hasProject(destSlug)) {
            destSlug = "$clean-fork-$n"
            n++
        }
        val dest = projectDir(destSlug)
        src.copyRecursively(dest, overwrite = true)
        val overlayId = overlayAppId ?: clean
        val overlay = OverlayStore.dir(context, overlayId)
        if (overlay.isDirectory) overlay.copyRecursively(dest, overwrite = true)
        val manifestFile = File(dest, "manifest.json")
        val manifest = org.json.JSONObject(manifestFile.readText())
        manifest.put("id", destSlug)
        manifest.put("forked_from", org.json.JSONObject().put("id", clean))
        manifestFile.writeText(manifest.toString(2))
        bumpPreview()
        return destSlug
    }

    fun resetOverlay(appId: String) {
        OverlayStore.reset(OverlayStore.dir(context, appId))
        runCatching { DepStore.sweep(context) }
        bumpPreview()
    }

    fun rollbackPackage(slug: String): Unit = synchronized(storeLock) {
        val clean = requireSlug(slug)
        val backup = File(context.filesDir, "deft/rollback/$clean")
        if (!backup.isDirectory) throw IllegalArgumentException("nothing to roll back")
        val dir = projectDir(clean)
        dir.deleteRecursively()
        backup.copyRecursively(dir, overwrite = true)
        backup.deleteRecursively()
        val backupKey = File(context.filesDir, "deft/rollback/$clean.pub")
        if (backupKey.isFile) {
            backupKey.copyTo(File(context.filesDir, "deft/keys/$clean.pub"), overwrite = true)
            backupKey.delete()
        }
        // A key pinned by the rolled-back version stays: a signature seen once is always required.
        val backupSite = File(context.filesDir, "deft/rollback/$clean.site")
        if (backupSite.isFile) {
            backupSite.copyTo(File(context.filesDir, "deft/keys/$clean.site"), overwrite = true)
            backupSite.delete()
        } else {
            // The older version had no site pin; the newer one added it, and it must not outlive the version it described.
            File(context.filesDir, "deft/keys/$clean.site").delete()
        }
        // The accepted version goes back too, so the rolled-back app is the one the pins describe.
        val backupVersion = File(context.filesDir, "deft/rollback/$clean.version")
        if (backupVersion.isFile) {
            backupVersion.copyTo(File(context.filesDir, "deft/keys/$clean.version"), overwrite = true)
            backupVersion.delete()
        } else {
            File(context.filesDir, "deft/keys/$clean.version").delete()
        }
        runCatching { DepStore.sweep(context) }
        bumpPreview()
    }

    fun edit(relative: String, old: String, new: String, slug: String) {
        if (old.isEmpty()) throw IllegalArgumentException("old_string required")
        if (overlayDirIfPackaged(slug) != null) {
            val text = read(relative, slug)
            val first = text.indexOf(old)
            if (first < 0) throw IllegalArgumentException("old_string not found in $relative")
            if (text.indexOf(old, first + old.length) >= 0) {
                throw IllegalArgumentException("old_string matches more than once in $relative")
            }
            write(relative, text.replaceFirst(old, new), slug)
            return
        }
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
        DeftPaths.requireContentSize(DeftPaths.parse(relative), next.toByteArray(Charsets.UTF_8).size.toLong())
        file.writeText(next)
        bumpPreview()
    }

    fun delete(relative: String, slug: String) {
        val overlay = overlayDirIfPackaged(slug)
        if (overlay != null) {
            OverlayStore.deletePath(overlay, relative, "")
            bumpPreview()
            return
        }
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
        const val HOST_SUFFIX = ".app.deft.internal"
        private val SLUG = Regex("^[a-z0-9-]{1,40}$")

        /** Held while installs, rollbacks, deletes and crash recovery change a project folder and its pins. */
        private val storeLock = Any()
        private val RESERVED = setOf("home", "home-canvas")
        val MAX_BYTES: Long get() = DeftPaths.active.maxTextBytes

        fun requireSlug(raw: String): String {
            val slug = raw.trim().lowercase()
            if (!SLUG.matches(slug)) throw IllegalArgumentException("slug must be 1-40 chars [a-z0-9-]")
            if (slug in RESERVED) throw IllegalArgumentException("slug '$slug' is reserved")
            return slug
        }

        fun webAppId(slug: String): String = ID_PREFIX + requireSlug(slug)

        /** Legacy slug origin; only for rows created before and the throwaway verifier. */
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
    /** Declared `network` origins (the manifest's, before any consent). */
    val network: List<String> = emptyList(),
    /** The declared widget page and sizes; null when the app has no widget. */
    val widget: app.deft.registry.DeftWidget? = null,
)
