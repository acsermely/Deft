package app.barebone.bridge.modules

import app.barebone.bridge.BridgeBytes
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.DevelopReview
import app.barebone.bridge.DevelopLogBuffer
import app.barebone.bridge.DevelopLogs
import app.barebone.bridge.DevelopReviewChange
import app.barebone.bridge.HostDevelop
import app.barebone.bridge.HostRuntime
import app.barebone.bridge.HostSurfaces
import app.barebone.bridge.UserGesture
import app.barebone.bridge.develop.DevelopDiff
import app.barebone.bridge.develop.DevelopPaths
import app.barebone.bridge.develop.DevelopSpec
import app.barebone.bridge.develop.DevelopStaging
import app.barebone.bridge.develop.DevelopTree
import app.barebone.bridge.files.FilesText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

// DEVICE-UNCHECKED (develop): built and unit-tested on the JVM (paths, staging, edits, apply with a fake host), but the
// developer has not checked it on a real device yet. Check: an installed web app granted apps.develop lists the
// agent-made apps, stages a change and applies it with no question; a change that adds a
// capability opens the Apply screen (Cancel changes nothing, Apply grants nothing).
// Remove this note once checked.
/**
 * `develop.*` (`apps.develop`): an installed web app builds the agent-made apps on this phone the way the launcher's own
 * agent does. Files are read through a merged view (the live app with the app's staged changes laid over it); every
 * write goes to a staging folder beside the live app, and [apply] makes the staged version live in one go. The user
 * allowed that with the `apps.develop` grant, so it asks nothing, except when the change makes the app declare a new
 * capability: then the launcher's own Apply screen decides. Checking, previewing and undoing are the developing
 * app's own business: it reads the files and does that itself. Nothing here grants a capability.
 *
 * What an app can reach: the workspaces folder of this launcher (never a website app, never the app itself, never the
 * grants, keys or any other launcher data), each path confined to one workspace. `develop.logs` reads the errors and
 * warnings the page of another agent-made app logged (see [DevelopLogs]); it never reads the app's own.
 *
 * [host], [gesture], [onScreen] and [logs] are the launcher's pieces, replaceable in the JVM tests.
 */
class DevelopModule(
    private val host: () -> HostDevelop? = { HostRuntime.develop },
    /** True once per genuine tap on the app's page ([UserGesture.consume]). */
    private val gesture: (String) -> Boolean = { UserGesture.consume(it) },
    /** True while the calling app's screen is in front. */
    private val onScreen: (BridgeRequest) -> Boolean = { HostSurfaces.forRequest(it) != null },
    /** The errors and warnings of the agent-made apps, in memory. */
    private val logs: () -> DevelopLogBuffer = { DevelopLogs.buffer },
) : BridgeModule {
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** A refusal that is not a bad argument (the app may not do this at all). */
    private class Refusal(message: String) : Exception(message)

    private class Ws(val slug: String, val live: File, val staging: DevelopStaging)

    override suspend fun invoke(request: BridgeRequest): BridgeOutcome {
        val h = host() ?: return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "Building apps is not available in this build")
        return try {
            withContext(Dispatchers.IO) { dispatch(h, request) }
        } catch (e: IllegalArgumentException) {
            BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, e.message ?: "invalid arguments")
        } catch (e: Refusal) {
            BridgeOutcome.Err(BridgeErrors.FAILED, e.message.orEmpty())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            BridgeOutcome.Err(BridgeErrors.FAILED, e.message ?: "failed")
        }
    }

    private suspend fun dispatch(h: HostDevelop, r: BridgeRequest): BridgeOutcome = when (r.method) {
        "develop.list" -> list(h, r)
        "develop.create" -> create(h, r)
        "develop.import" -> import(h, r)
        "develop.importAccess" -> importAccess(h)
        "develop.allowImport" -> allowImport(h, r)
        "develop.files" -> files(h, r)
        "develop.logs" -> logs(h, r)
        "develop.read" -> read(h, r)
        "develop.grep" -> grep(h, r)
        "develop.glob" -> glob(h, r)
        "develop.write" -> locked(h, r) { write(h, r, it) }
        "develop.edit" -> locked(h, r) { edit(h, r, it) }
        "develop.delete" -> locked(h, r) { delete(h, r, it) }
        "develop.staged" -> staged(h, r)
        "develop.discard" -> locked(h, r) { discard(r, it) }
        "develop.apply" -> apply(h, r)
        "develop.open" -> openApp(h, r)
        else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, r.method)
    }

    // ---- workspaces ----

    private suspend fun list(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val rows = h.workspaces().filter { !h.isOwnWorkspace(r.webAppId, it.slug) }.sortedBy { it.slug }
        return BridgeOutcome.Ok(
            buildJsonArray {
                for (w in rows) {
                    add(
                        buildJsonObject {
                            put("slug", w.slug)
                            put("name", w.name)
                            put("updatedAt", w.updatedAt)
                            put("installed", w.installed)
                        },
                    )
                }
            },
            metadata = """{"count":${rows.size}}""",
        )
    }

    private fun importAccess(h: HostDevelop): BridgeOutcome = BridgeOutcome.Ok(
        buildJsonObject { put("granted", h.importAvailable && h.canImport()); put("available", h.importAvailable) },
    )

    private suspend fun allowImport(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        if (!h.importAvailable) return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "Phone folders are not available in this build")
        if (!onScreen(r)) return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, BridgeErrors.NOT_ON_SCREEN)
        if (h.canImport()) return BridgeOutcome.Ok(buildJsonObject { put("granted", true) })
        // Same rule as apply: the system screen opens only from a tap the user just made on the app's page.
        if (!gesture(r.webAppId)) {
            return BridgeOutcome.Err(BridgeErrors.DENIED, "Allowing access starts only from a tap on the app: call it from a button the user just tapped")
        }
        return BridgeOutcome.Ok(buildJsonObject { put("granted", h.requestImportAccess()) })
    }

    /** Opens the live app the way the home screen does. It leaves the calling app, so it takes a tap there. */
    private suspend fun openApp(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val slug = h.requireSlug(str(r, "slug"))
        if (h.liveDir(slug) == null) throw IllegalArgumentException("no app $slug")
        if (!onScreen(r)) return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, BridgeErrors.NOT_ON_SCREEN)
        if (!gesture(r.webAppId)) {
            return BridgeOutcome.Err(BridgeErrors.DENIED, "Opening an app starts only from a tap on the app: call it from a button the user just tapped")
        }
        val opened = h.openApp(slug, r.webAppId)
        return BridgeOutcome.Ok(buildJsonObject { put("opened", opened) }, metadata = meta(slug))
    }

    private suspend fun create(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val slug = h.requireSlug(str(r, "name"))
        if (h.isOwnWorkspace(r.webAppId, slug)) throw Refusal("This app cannot change itself")
        if (h.liveDir(slug) != null) throw IllegalArgumentException("app $slug already exists")
        val made = h.create(slug)
        return BridgeOutcome.Ok(buildJsonObject { put("slug", made) }, metadata = meta(made))
    }

    private suspend fun import(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val slug = h.requireSlug(str(r, "slug"))
        if (h.liveDir(slug) != null) throw IllegalArgumentException("app $slug is already a workspace")
        if (h.workspaces().none { it.slug == slug && !it.installed }) {
            throw IllegalArgumentException("no folder $slug in Documents/myapps to import")
        }
        val made = h.importShared(slug)
        return BridgeOutcome.Ok(buildJsonObject { put("slug", made) }, metadata = meta(made))
    }

    // ---- reading ----

    private suspend fun files(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val ws = open(h, r)
        val live = ws.staging.liveFiles()
        val rows = ws.staging.merged().values.map { e ->
            val state = when {
                !e.staged -> "unchanged"
                !live.containsKey(e.rel) -> "added"
                live[e.rel]!!.readBytes().contentEquals(e.file.readBytes()) -> "unchanged"
                else -> "modified"
            }
            Triple(e.rel, e.file.length(), state)
        }
        return BridgeOutcome.Ok(
            buildJsonObject {
                put(
                    "files",
                    buildJsonArray {
                        for ((p, size, state) in rows) {
                            add(buildJsonObject { put("path", p); put("size", size); put("state", state) })
                        }
                    },
                )
            },
            metadata = meta(ws.slug),
        )
    }

    // DEVICE-UNCHECKED (develop logs): the page's console errors and warnings, a renderer that went away and failed
    // bridge calls are recorded on a phone only. Check: an agent-made app throws in a click handler and calls a bridge
    // method it has no grant for; a second app's develop.logs shows both (source "console", "bridge"); the first app's
    // develop.logs after its own develop.apply is empty.
    private suspend fun logs(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val slug = h.requireSlug(str(r, "slug"))
        if (h.isOwnWorkspace(r.webAppId, slug)) throw Refusal("This app cannot read its own errors")
        if (h.liveDir(slug) == null) throw IllegalArgumentException("unknown app $slug")
        // A folder not imported yet has no installed app, and a website has no workspace at all.
        val appId = h.appIdOf(slug) ?: throw IllegalArgumentException("app $slug is not installed")
        val since = num(r, "since")?.toLong()
        val read = logs().read(appId, since)
        return BridgeOutcome.Ok(
            buildJsonObject {
                put(
                    "entries",
                    buildJsonArray {
                        for (e in read.entries) {
                            add(
                                buildJsonObject {
                                    put("at", e.at)
                                    put("level", e.level)
                                    put("source", e.source)
                                    put("message", e.message)
                                    e.url?.let { put("url", it) }
                                    e.line?.let { put("line", it) }
                                },
                            )
                        }
                    },
                )
                put("truncated", read.truncated)
            },
            metadata = """{"slug":"$slug","entries":${read.entries.size}}""",
        )
    }

    private suspend fun read(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val ws = open(h, r)
        val path = path(h, r)
        val entry = ws.staging.merged()[path] ?: throw IllegalArgumentException("no such file: $path")
        if (entry.file.length() > FilesText.MAX_TEXT) throw IllegalArgumentException("file is larger than ${FilesText.MAX_TEXT} bytes")
        val bytes = entry.file.readBytes()
        if (bool(r, "bytes") == true) {
            return BridgeOutcome.Ok(
                buildJsonObject { put("data", BridgeBytes.json(bytes)); put("staged", entry.staged) },
                metadata = meta(ws.slug, path),
            )
        }
        val text = (if (FilesText.looksBinary(bytes)) null else FilesText.decode(bytes))
            ?: throw IllegalArgumentException("$path is not a text file")
        val offset = int(r, "offset")?.also { if (it < 1) throw IllegalArgumentException("offset starts at 1") }
        val limit = int(r, "limit")?.also { if (it < 0) throw IllegalArgumentException("limit must not be negative") }
        val range = FilesText.range(text, offset ?: 1, limit)
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("data", range.text)
                put("totalLines", range.totalLines)
                put("truncated", range.truncated)
                put("staged", entry.staged)
            },
            metadata = meta(ws.slug, path),
        )
    }

    private suspend fun grep(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val ws = open(h, r)
        val opts = FilesText.GrepOptions(
            pattern = str(r, "pattern"),
            regex = bool(r, "regex") ?: true,
            ignoreCase = bool(r, "ignoreCase") ?: false,
            glob = opt(r, "glob"),
            maxResults = (int(r, "maxResults") ?: FilesText.GREP_DEFAULT).coerceIn(1, FilesText.GREP_CAP),
            context = (int(r, "context") ?: 0).coerceIn(0, 5),
        )
        val (re, err) = FilesText.compile(opts)
        if (re == null) throw IllegalArgumentException(err ?: "invalid pattern")
        val result = FilesText.grep(DevelopTree.of(ws.staging.merged().values), opts, re)
        return BridgeOutcome.Ok(
            buildJsonObject {
                put(
                    "matches",
                    buildJsonArray {
                        for (m in result.matches) {
                            add(
                                buildJsonObject {
                                    put("path", m.path)
                                    put("line", m.line)
                                    put("text", m.text)
                                    if (m.before.isNotEmpty()) put("before", buildJsonArray { m.before.forEach { add(JsonPrimitive(it)) } })
                                    if (m.after.isNotEmpty()) put("after", buildJsonArray { m.after.forEach { add(JsonPrimitive(it)) } })
                                },
                            )
                        }
                    },
                )
                put("truncated", result.truncated)
            },
            metadata = """{"slug":"${ws.slug}","matches":${result.matches.size}}""",
        )
    }

    private suspend fun glob(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val ws = open(h, r)
        val max = (int(r, "maxResults") ?: FilesText.GLOB_DEFAULT).coerceIn(1, FilesText.GLOB_CAP)
        val result = FilesText.glob(DevelopTree.of(ws.staging.merged().values), str(r, "pattern"), max)
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("paths", buildJsonArray { result.paths.forEach { add(JsonPrimitive(it)) } })
                put("truncated", result.truncated)
            },
            metadata = meta(ws.slug),
        )
    }

    // ---- staging ----

    private fun write(h: HostDevelop, r: BridgeRequest, ws: Ws): BridgeOutcome {
        val path = path(h, r)
        val content = str(r, "content")
        val created = stage(h, ws, path, content)
        return BridgeOutcome.Ok(
            buildJsonObject { put("path", path); put("bytes", content.toByteArray().size); put("created", created) },
            metadata = meta(ws.slug, path),
        )
    }

    /** The checks every staged write passes, then the write. True when the file is new to the staged version. */
    private fun stage(h: HostDevelop, ws: Ws, path: String, content: String): Boolean {
        val bytes = content.toByteArray(Charsets.UTF_8)
        h.checkSize(path, bytes.size.toLong())
        if (path == "manifest.json") h.checkManifest(content, ws.slug)
        val merged = ws.staging.merged()
        val limit = minOf(h.maxFiles, DevelopSpec.FILES_MAX)
        if (!merged.containsKey(path) && merged.size >= limit) throw IllegalArgumentException("app has $limit files already")
        val stagedNow = ws.staging.stagedSize() - (merged[path]?.takeIf { it.staged }?.file?.length() ?: 0L)
        if (stagedNow + bytes.size > DevelopSpec.MAX_STAGED_BYTES) {
            throw IllegalArgumentException("too much staged for ${ws.slug} (${DevelopSpec.MAX_STAGED_BYTES} bytes); apply or discard first")
        }
        return ws.staging.write(path, bytes)
    }

    private fun edit(h: HostDevelop, r: BridgeRequest, ws: Ws): BridgeOutcome {
        val path = path(h, r)
        val entry = ws.staging.merged()[path] ?: throw IllegalArgumentException("no such file: $path")
        val bytes = entry.file.readBytes()
        val text = (if (FilesText.looksBinary(bytes)) null else FilesText.decode(bytes))
            ?: throw IllegalArgumentException("$path is not a text file")
        return when (val e = FilesText.edit(text, str(r, "oldText"), str(r, "newText"), bool(r, "replaceAll") ?: false)) {
            is FilesText.Edit.Fail -> throw IllegalArgumentException(e.message)
            is FilesText.Edit.Done -> {
                stage(h, ws, path, e.text)
                BridgeOutcome.Ok(buildJsonObject { put("replacements", e.replacements) }, metadata = meta(ws.slug, path))
            }
        }
    }

    private fun delete(h: HostDevelop, r: BridgeRequest, ws: Ws): BridgeOutcome {
        val path = path(h, r)
        if (path == "manifest.json") throw IllegalArgumentException("manifest.json cannot be deleted")
        ws.staging.delete(path)
        return BridgeOutcome.Ok(JsonNull, metadata = meta(ws.slug, path))
    }

    private suspend fun staged(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val ws = open(h, r)
        var budget = DevelopSpec.MAX_DIFF_TOTAL
        var truncated = false
        val rows = ws.staging.changes().map { c ->
            val d = diffOf(c)
            val shown = if (d.text.length <= budget) d.text else { truncated = true; "" }
            budget -= shown.length
            DevelopReviewChange(c.path, c.state.wire, d.added, d.removed, shown)
        }
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("changes", changesJson(rows))
                put("truncated", truncated)
            },
            metadata = """{"slug":"${ws.slug}","changes":${rows.size}}""",
        )
    }

    private fun discard(r: BridgeRequest, ws: Ws): BridgeOutcome {
        val n = ws.staging.discard()
        return BridgeOutcome.Ok(buildJsonObject { put("discarded", n) }, metadata = meta(ws.slug))
    }

    // ---- apply ----

    private class Snapshot(val changes: List<DevelopStaging.Change>, val review: DevelopReview)

    private suspend fun apply(h: HostDevelop, r: BridgeRequest): BridgeOutcome {
        val ws = open(h, r)
        val key = lockKey(r, ws.slug)
        val snap = locks.getOrPut(key) { Mutex() }.withLock { snapshot(h, r, ws) }
            ?: return BridgeOutcome.Ok(
                buildJsonObject { put("applied", false); put("changes", 0); put("newCapabilities", JsonArray(emptyList())) },
                metadata = meta(ws.slug),
            )
        // A capability the app did not declare before: the user decides on the launcher's own screen, opened by their own
        // tap. The snapshot is what it shows and what is written.
        val asks = snap.review.newCapabilities.isNotEmpty()
        if (asks && !onScreen(r)) return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, BridgeErrors.NOT_ON_SCREEN)
        if (asks && !gesture(r.webAppId)) {
            return BridgeOutcome.Err(
                BridgeErrors.DENIED,
                "This change adds a permission (${snap.review.newCapabilities.joinToString()}), so it needs a tap: call apply from a button the user just tapped",
            )
        }
        if (asks && !h.confirmApply(snap.review)) {
            return BridgeOutcome.Ok(
                buildJsonObject { put("applied", false); put("changes", snap.changes.size); put("newCapabilities", JsonArray(emptyList())) },
                metadata = """{"slug":"${ws.slug}","applied":false}""",
            )
        }
        locks.getOrPut(key) { Mutex() }.withLock {
            writeSnapshot(h, ws, snap)
            ws.staging.clearApplied(snap.changes)
        }
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("applied", true)
                put("changes", snap.changes.size)
                put("newCapabilities", buildJsonArray { snap.review.newCapabilities.forEach { add(JsonPrimitive(it)) } })
            },
            metadata = """{"slug":"${ws.slug}","applied":true,"changes":${snap.changes.size}}""",
        )
    }

    /** The changes as they are now, checked, linted and described for the Apply screen. Null when nothing is staged. */
    private suspend fun snapshot(h: HostDevelop, r: BridgeRequest, ws: Ws): Snapshot? {
        val changes = ws.staging.changes()
        if (changes.isEmpty()) return null
        val merged = ws.staging.merged()
        if (!merged.containsKey("manifest.json")) throw IllegalArgumentException("the app has no manifest.json")
        val manifestChange = changes.firstOrNull { it.path == "manifest.json" }
        val stagedManifest = String(merged.getValue("manifest.json").file.readBytes(), Charsets.UTF_8)
        // The same gate every install path uses: a capability this build does not have is refused here, before any screen.
        if (manifestChange != null) h.checkManifest(stagedManifest, ws.slug)
        val liveManifest = ws.live.resolve("manifest.json").takeIf { it.isFile }?.readText().orEmpty()
        val declared = h.declaredCapabilities(stagedManifest)
        val before = h.declaredCapabilities(liveManifest)
        val findings = h.lint(lintInput(merged.values))
        var budget = DevelopSpec.MAX_DIFF_TOTAL
        val rows = changes.map { c ->
            val d = diffOf(c)
            val shown = if (d.text.length <= budget) d.text else ""
            budget -= shown.length
            DevelopReviewChange(c.path, c.state.wire, d.added, d.removed, shown)
        }
        val review = DevelopReview(
            webAppId = r.webAppId,
            developerName = h.appName(r.webAppId),
            slug = ws.slug,
            appName = h.manifestName(stagedManifest) ?: ws.slug,
            changes = rows,
            findings = findings,
            declaredCapabilities = declared,
            newCapabilities = declared.filter { it !in before },
            removedCapabilities = before.filter { it !in declared },
        )
        return Snapshot(changes, review)
    }

    /** Writes the snapshot, unless the live files moved on since it was taken. */
    private suspend fun writeSnapshot(h: HostDevelop, ws: Ws, snap: Snapshot) {
        val liveNow = ws.staging.liveFiles()
        for (c in snap.changes) {
            val now = liveNow[c.path]?.readBytes()
            if (DevelopStaging.sha256(now) != DevelopStaging.sha256(c.before)) {
                throw Refusal("${c.path} changed meanwhile. Nothing was applied; try again.")
            }
        }
        val changes = snap.changes
        // Every target is resolved (and refused if it leaves the app) before anything is written.
        val targets = changes.associateWith { DevelopPaths.resolveInside(ws.live, it.path) }
        // The manifest last: an app never has a new manifest with the files it names missing.
        val ordered = changes.sortedBy { if (it.path == "manifest.json") 1 else 0 }
        for (c in ordered) {
            val target = targets.getValue(c)
            if (c.state == DevelopStaging.State.DELETED) {
                target.delete()
                var dir = target.parentFile
                while (dir != null && dir != ws.live.canonicalFile && dir.isDirectory && dir.list().isNullOrEmpty()) {
                    val up = dir.parentFile
                    dir.delete()
                    dir = up
                }
            } else {
                target.parentFile?.mkdirs()
                FilesText.writeAtomic(target, c.after!!)
            }
        }
        h.afterApply(ws.slug, changes.any { it.path == "manifest.json" })
    }

    // ---- shared ----

    private suspend fun locked(h: HostDevelop, r: BridgeRequest, block: (Ws) -> BridgeOutcome): BridgeOutcome {
        val ws = open(h, r)
        return locks.getOrPut(lockKey(r, ws.slug)) { Mutex() }.withLock { block(ws) }
    }

    private fun lockKey(r: BridgeRequest, slug: String) = devKey(r.webAppId) + "/" + slug

    private suspend fun open(h: HostDevelop, r: BridgeRequest): Ws {
        val slug = h.requireSlug(str(r, "slug"))
        if (h.isOwnWorkspace(r.webAppId, slug)) throw Refusal("This app cannot change itself")
        val live = h.liveDir(slug) ?: throw IllegalArgumentException("unknown app $slug (create it, or import it from Documents/myapps)")
        val base = File(h.stagingRoot(), devKey(r.webAppId))
        return Ws(slug, live, DevelopStaging(live, File(base, slug)))
    }

    private fun path(h: HostDevelop, r: BridgeRequest): String {
        val p = DevelopPaths.normalize(str(r, "path"))
        h.checkPath(p)
        return p
    }

    private fun lintInput(entries: Collection<DevelopStaging.Entry>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (e in entries) {
            val ext = e.rel.substringAfterLast('.', "").lowercase()
            if (ext == DevelopSpec.WASM_EXT) { out[e.rel] = ""; continue }
            if (ext !in DevelopSpec.TEXT_EXT) continue
            if (e.file.length() > DevelopSpec.MAX_TEXT_FILE) continue
            out[e.rel] = runCatching { e.file.readText() }.getOrDefault("")
        }
        return out
    }

    private fun diffOf(c: DevelopStaging.Change): DevelopDiff.Result {
        val before = c.before?.let { FilesText.decode(it) }
        val after = c.after?.let { FilesText.decode(it) }
        val binary = (c.before != null && before == null) || (c.after != null && after == null) ||
            (c.before?.let { FilesText.looksBinary(it) } == true) || (c.after?.let { FilesText.looksBinary(it) } == true)
        if (binary) return DevelopDiff.Result("binary file ${c.state.wire}", 0, 0)
        return DevelopDiff.unified(c.path, before, after)
    }

    private fun changesJson(rows: List<DevelopReviewChange>): JsonArray = buildJsonArray {
        for (c in rows) {
            add(buildJsonObject { put("path", c.path); put("state", c.state); put("added", c.added); put("removed", c.removed); put("diff", c.diff) })
        }
    }

    private fun meta(slug: String, path: String? = null): String =
        if (path == null) """{"slug":"$slug"}""" else """{"slug":"$slug","path":"${path.replace("\"", "")}"}"""

    private fun arg(r: BridgeRequest, key: String): JsonElement? = r.args[key]?.takeIf { it !is JsonNull }

    private fun str(r: BridgeRequest, key: String): String =
        (arg(r, key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IllegalArgumentException("$key must be a string")

    private fun opt(r: BridgeRequest, key: String): String? = arg(r, key)?.let { str(r, key) }

    private fun int(r: BridgeRequest, key: String): Int? = arg(r, key)?.let {
        (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.contentOrNull?.toDoubleOrNull()?.toInt()
            ?: throw IllegalArgumentException("$key must be a number")
    }

    private fun num(r: BridgeRequest, key: String): Double? = arg(r, key)?.let {
        (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.contentOrNull?.toDoubleOrNull()
            ?: throw IllegalArgumentException("$key must be a number")
    }

    private fun bool(r: BridgeRequest, key: String): Boolean? = arg(r, key)?.let {
        (it as? JsonPrimitive)?.booleanOrNull ?: throw IllegalArgumentException("$key must be true or false")
    }

    companion object {
        /** The folder name of one developing app below the staging root (a hash, so no id reaches the file system). */
        fun devKey(webAppId: String): String =
            MessageDigest.getInstance("SHA-256").digest(webAppId.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}
