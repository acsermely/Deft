package app.barebone.bridge.modules

import app.barebone.bridge.BridgeBytes
import app.barebone.bridge.HostRuntime
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.os.Environment
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgePicks
import app.barebone.bridge.MediaPickResult
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.jsonArg
import app.barebone.ui.files.MediaPickActivity
import app.barebone.ui.files.SaveAsActivity
import app.barebone.ui.files.TreePickActivity
import kotlinx.coroutines.withTimeoutOrNull
import app.barebone.bridge.files.FileNode
import app.barebone.bridge.files.FilesText
import app.barebone.bridge.files.FsNode
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import app.barebone.catalog.Capability
import app.barebone.catalog.isGranted
import app.barebone.special.SystemAccess
import java.io.File
import java.util.UUID

class FilesModule(
    private val context: Context,
) : BridgeModule {
    override suspend fun invoke(request: BridgeRequest): BridgeOutcome {
        val app = HostRuntime.repository.getApp(request.webAppId)
            ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "unknown app")
        return when (request.method) {
            "files.pickTree" -> pickTree(app.id, app.filesTreeUri)
            "files.allowAll" -> allowAll()
            "files.pickMedia" -> pickMedia(request)
            "files.saveAs" -> saveAs(request)
            "files.listVolumes" -> withAccess(app) { mode -> listVolumes(mode, app) }
            "files.listDir" -> withAccess(app) { mode -> listDir(mode, app, request) }
            "files.stat" -> withAccess(app) { mode -> stat(mode, app, request) }
            "files.read" -> withAccess(app) { mode -> read(mode, app, request) }
            "files.write" -> withAccess(app) { mode -> write(mode, app, request) }
            "files.grep" -> withAccess(app) { mode -> grep(mode, app, request) }
            "files.glob" -> withAccess(app) { mode -> glob(mode, app, request) }
            "files.edit" -> withAccess(app) { mode -> edit(mode, app, request) }
            "files.append" -> withAccess(app) { mode -> append(mode, app, request) }
            "files.mkdir" -> withAccess(app) { mode -> mkdir(mode, app, request) }
            "files.copy" -> withAccess(app) { mode -> copy(mode, app, request) }
            "files.move", "files.rename" -> withAccess(app) { mode -> move(mode, app, request) }
            "files.delete" -> withAccess(app) { mode -> delete(mode, app, request) }
            "files.share", "files.openWith" -> withAccess(app) { mode -> openWith(mode, app, request) }
            else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        }
    }

    /** A folder the user picked, or plain paths below [FileAccess.roots]. */
    private enum class AccessMode { SAF, PATHS }

    private data class FileAccess(val mode: AccessMode, val treeUri: String? = null, val roots: List<File> = emptyList())

    private suspend fun withAccess(
        app: app.barebone.data.InstalledWebApp,
        block: (FileAccess) -> BridgeOutcome,
    ): BridgeOutcome {
        val all = HostRuntime.repository.grantLevel(app.id, Capability.FILES_ALL).isGranted()
        if (all && SystemAccess.ALL_FILES.isGranted(context)) return block(FileAccess(AccessMode.PATHS, roots = volumes()))
        val tree = app.filesTreeUri
        if (!tree.isNullOrBlank()) {
            return block(FileAccess(AccessMode.SAF, tree))
        }
        // Without a picked folder the path-based methods reach Downloads only.
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).canonicalFile
        return block(FileAccess(AccessMode.PATHS, roots = listOf(downloads)))
    }

    private suspend fun pickTree(webAppId: String, existing: String?): BridgeOutcome {
        val id = UUID.randomUUID().toString()
        val deferred = BridgePicks.registerTree(id)
        val intent = Intent(context, TreePickActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(TreePickActivity.EXTRA_REQUEST_ID, id)
            putExtra(TreePickActivity.EXTRA_WEB_APP_ID, webAppId)
            if (!existing.isNullOrBlank()) putExtra(TreePickActivity.EXTRA_INITIAL_URI, existing.toUri())
        }
        context.startActivity(intent)
        val uri = try {
            withTimeoutOrNull(BridgePicks.RESULT_TIMEOUT_MS) { deferred.await() }
        } finally {
            BridgePicks.forget(id)
        }
        return if (uri == null) {
            BridgeOutcome.Err(BridgeErrors.CANCELLED, "Folder picker cancelled")
        } else {
            BridgeOutcome.Ok(buildJsonObject { put("handle", JsonPrimitive(treeHandle(uri))) })
        }
    }

    /**
     * `files.saveAs {name, mime?, data}` and `<a download>`. The user picks the
     * destination in the system dialog; nothing else on the device is touched.
     */
    private suspend fun saveAs(request: BridgeRequest): BridgeOutcome {
        val name = jsonArg(request.args, "name")?.replace(Regex("[\\r\\n/\\\\]"), "_")?.take(120)
            ?.ifBlank { null } ?: "download"
        val bytes = BridgeBytes.read(request.args["data"])
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "data (bytes) required")
        if (bytes.size > MAX_SAVE_BYTES) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "file larger than $MAX_SAVE_BYTES bytes")
        val id = UUID.randomUUID().toString()
        val staging = File(File(context.cacheDir, "saveas").apply { mkdirs() }, id)
        staging.writeBytes(bytes)
        val deferred = BridgePicks.registerSave(id)
        context.startActivity(
            Intent(context, SaveAsActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(SaveAsActivity.EXTRA_REQUEST_ID, id)
                putExtra(SaveAsActivity.EXTRA_PATH, staging.absolutePath)
                putExtra(SaveAsActivity.EXTRA_NAME, name)
            },
        )
        val uri = try {
            withTimeoutOrNull(BridgePicks.RESULT_TIMEOUT_MS) { deferred.await() }
        } finally {
            BridgePicks.forget(id)
            staging.delete()
        }
        return if (uri == null) {
            BridgeOutcome.Err(BridgeErrors.CANCELLED, "Save cancelled")
        } else {
            BridgeOutcome.Ok(buildJsonObject { put("name", JsonPrimitive(name)) })
        }
    }

    private suspend fun pickMedia(request: BridgeRequest): BridgeOutcome {
        val id = UUID.randomUUID().toString()
        val deferred = BridgePicks.registerMedia(id)
        val mime = jsonArg(request.args, "mime") ?: "image/*"
        if (!app.barebone.webview.PickedMedia.isPickMime(mime)) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "mime must be image/*, video/*, audio/* or a type under them")
        }
        val intent = Intent(context, MediaPickActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(MediaPickActivity.EXTRA_REQUEST_ID, id)
            putExtra(MediaPickActivity.EXTRA_MIME, mime)
        }
        context.startActivity(intent)
        val result = try {
            withTimeoutOrNull(BridgePicks.RESULT_TIMEOUT_MS) { deferred.await() }
        } finally {
            BridgePicks.forget(id)
        } ?: MediaPickResult(null, null)
        return if (result.uri == null) {
            BridgeOutcome.Err(BridgeErrors.CANCELLED, "Media picker cancelled")
        } else {
            val mime = result.mime ?: "application/octet-stream"
            BridgeOutcome.Ok(
                buildJsonObject {
                    put("mime", JsonPrimitive(mime))
                    // Same-origin URL the page can load in an <img>: the opaque handle of the pick. The content://
                    // uri behind it stays on the host.
                    put("url", JsonPrimitive(app.barebone.webview.PickedMedia.register(request.webAppId, result.uri!!, mime)))
                },
            )
        }
    }

    /**
     * The opaque handle of a picked folder: a hash of its SAF tree uri, so the page can tell folders apart (pickTree,
     * listVolumes) without seeing an Android uri. Paths under it are what the page passes back.
     */
    private fun volumeName(root: File): String =
        if (root == Environment.getExternalStorageDirectory().canonicalFile) "Phone storage" else root.name.ifBlank { root.path }

    private fun treeHandle(uri: String): String =
        "tree-" + java.security.MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()).take(8)
            .joinToString("") { "%02x".format(it) }

    /** Shared storage and any mounted card, for files.all. */
    private fun volumes(): List<File> =
        context.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { it.directory?.canonicalFile }

    /** What `files.allowAll` answers. With Android's switch off the bridge opens its page and calls again. */
    private fun allowAll(): BridgeOutcome =
        if (SystemAccess.ALL_FILES.isGranted(context)) BridgeOutcome.Ok(buildJsonObject { put("granted", JsonPrimitive(true)) })
        else BridgeOutcome.Err(BridgeErrors.OS_PERMISSION_MISSING, "All files access is off for Barebone in Android settings")

    private fun resolveFile(raw: String, access: FileAccess): File {
        val file = File(raw).canonicalFile
        if (!FilePaths.allowed(file.path, access.roots.map { it.path })) throw SecurityException("path not in allowlist")
        return file
    }

    /** The shared folder itself (a volume, Downloads, or the folder the user picked): only what is in it can be moved or deleted. */
    private fun isRoot(access: FileAccess, path: String): Boolean =
        if (access.mode == AccessMode.SAF) path.split('/').all { it.isBlank() }
        else runCatching { File(path).canonicalFile in access.roots }.getOrDefault(false)

    private fun resolveSaf(treeUri: String, path: String): DocumentFile? {
        val root = DocumentFile.fromTreeUri(context, treeUri.toUri()) ?: return null
        if (path.isBlank()) return root
        var current = root
        for (segment in path.split('/').filter { it.isNotBlank() }) {
            if (segment == "." || segment == "..") return null
            current = current.findFile(segment) ?: return null
        }
        return current
    }

    private fun resolveParentSaf(treeUri: String, path: String): Pair<DocumentFile, String>? {
        val normalized = path.trim('/')
        if (normalized.isEmpty()) return null
        val parts = normalized.split('/')
        val name = parts.last()
        val parentPath = parts.dropLast(1).joinToString("/")
        val parent = resolveSaf(treeUri, parentPath) ?: return null
        if (!parent.isDirectory) return null
        return parent to name
    }

    private fun listVolumes(access: FileAccess, app: app.barebone.data.InstalledWebApp): BridgeOutcome {
        if (access.mode == AccessMode.SAF) {
            val root = DocumentFile.fromTreeUri(context, access.treeUri!!.toUri())
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "invalid tree uri")
            return BridgeOutcome.Ok(
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("path", JsonPrimitive(""))
                            put("name", JsonPrimitive(root.name ?: "Folder"))
                            put("handle", JsonPrimitive(treeHandle(access.treeUri)))
                        },
                    )
                },
            )
        }
        val arr = buildJsonArray {
            for (root in access.roots) {
                add(
                    buildJsonObject {
                        put("path", JsonPrimitive(root.path))
                        put("name", JsonPrimitive(volumeName(root)))
                    },
                )
            }
        }
        return BridgeOutcome.Ok(arr)
    }

    private fun listDir(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: ""
        if (path.isBlank() && access.mode != AccessMode.SAF) {
            val arr = buildJsonArray {
                for (root in access.roots) {
                    add(
                        buildJsonObject {
                            put("name", JsonPrimitive(volumeName(root)))
                            put("path", JsonPrimitive(root.path))
                            put("isDir", JsonPrimitive(true))
                            put("size", JsonPrimitive(0))
                        },
                    )
                }
            }
            return BridgeOutcome.Ok(arr)
        }
        if (access.mode == AccessMode.SAF) {
            val dir = resolveSaf(access.treeUri!!, path)
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "path not in granted tree")
            if (!dir.isDirectory) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not a directory")
            val childPathPrefix = if (path.isBlank()) "" else path.trimEnd('/') + "/"
            val arr = buildJsonArray {
                safChildren(access.treeUri!!.toUri(), DocumentsContract.getDocumentId(dir.uri), childPathPrefix)
                    .sortedBy { it.name.lowercase() }.forEach { child ->
                        add(
                            buildJsonObject {
                                put("name", JsonPrimitive(child.name))
                                put("path", JsonPrimitive(child.path))
                                put("isDir", JsonPrimitive(child.isDir))
                                put("size", JsonPrimitive(child.size))
                            },
                        )
                    }
            }
            return BridgeOutcome.Ok(arr)
        }
        val dir = runCatching { resolveFile(path, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        if (!dir.isDirectory) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not a directory")
        val arr = buildJsonArray {
            dir.listFiles()?.filter { FilePaths.allowed(it.path, access.roots.map { r -> r.path }) }?.sortedBy { it.name }?.forEach { child ->
                add(
                    buildJsonObject {
                        put("name", JsonPrimitive(child.name))
                        put("path", JsonPrimitive(child.path))
                        put("isDir", JsonPrimitive(child.isDirectory))
                        put("size", JsonPrimitive(if (child.isFile) child.length() else 0))
                    },
                )
            }
        }
        return BridgeOutcome.Ok(arr)
    }

    private fun stat(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        if (access.mode == AccessMode.SAF) {
            val doc = resolveSaf(access.treeUri!!, path)
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "path not in granted tree")
            return BridgeOutcome.Ok(
                buildJsonObject {
                    put("path", JsonPrimitive(path))
                    put("exists", JsonPrimitive(doc.exists()))
                    put("isDir", JsonPrimitive(doc.isDirectory))
                    put("size", JsonPrimitive(if (doc.isFile) doc.length() else 0))
                },
            )
        }
        val file = runCatching { resolveFile(path, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("path", JsonPrimitive(file.path))
                put("exists", JsonPrimitive(file.exists()))
                put("isDir", JsonPrimitive(file.isDirectory))
                put("size", JsonPrimitive(if (file.isFile) file.length() else 0))
            },
        )
    }

    private fun read(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        if (access.mode == AccessMode.SAF) {
            val doc = resolveSaf(access.treeUri!!, path)
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "path not in granted tree")
            if (!doc.isFile) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not a file")
            if (doc.length() > MAX_READ) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "file larger than 5MB")
            val name = doc.name ?: "file"
            if (isRanged(request)) {
                return readRanged(name, request) { context.contentResolver.openInputStream(doc.uri) }
            }
            val bytes = context.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() }
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not read file")
            return readWhole(bytes, name)
        }
        val file = runCatching { resolveFile(path, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        if (!file.isFile) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not a file")
        if (file.length() > MAX_READ) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "file larger than 5MB")
        if (isRanged(request)) return readRanged(file.name, request) { file.inputStream() }
        return readWhole(file.readBytes(), file.name)
    }

    private fun isRanged(request: BridgeRequest) =
        intArg(request.args, "offset") != null || intArg(request.args, "limit") != null

    private fun readWhole(bytes: ByteArray, name: String): BridgeOutcome =
        BridgeOutcome.Ok(
            buildJsonObject {
                put("data", BridgeBytes.json(bytes))
                put("mime", JsonPrimitive(mimeOf(name)))
            },
        )

    /**
     * With `offset` (1-based line) and/or `limit` (lines): the UTF-8 text of those lines plus `totalLines` and
     * `truncated` (more lines follow), read as a stream so a big file is never held or decoded whole. Without either,
     * the whole file as bytes ([readWhole]).
     */
    private fun readRanged(name: String, request: BridgeRequest, open: () -> java.io.InputStream?): BridgeOutcome {
        val offset = intArg(request.args, "offset")
        val limit = intArg(request.args, "limit")
        if ((offset != null && offset < 1) || (limit != null && limit < 1)) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "offset and limit must be 1 or more")
        }
        val r = try {
            open()?.use { FilesText.readRange(it, offset ?: 1, limit) }
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not read file")
        } catch (_: java.io.IOException) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not read file")
        }
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("data", BridgeBytes.json(r.bytes))
                put("mime", JsonPrimitive(mimeOf(name)))
                put("totalLines", JsonPrimitive(r.totalLines))
                put("truncated", JsonPrimitive(r.truncated))
            },
        )
    }

    private fun intArg(args: kotlinx.serialization.json.JsonObject, key: String): Int? =
        (args[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
            ?.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble())?.toInt()

    private fun boolArg(args: kotlinx.serialization.json.JsonObject, key: String): Boolean? =
        (args[key] as? JsonPrimitive)?.booleanOrNull

    // DEVICE-UNCHECKED (files): a picked folder is listed with one DocumentsContract child query per folder (id, name,
    // mime, size, last modified read from the cursor, nothing re-queried per node). JVM tests cannot run a document
    // provider, so check on a real tree: that every provider returns those five columns (a null SIZE or LAST_MODIFIED
    // reads as 0), that listDir/grep/glob results feed files.read unchanged, that glob order by lastModified is right,
    // and the speed against the 10 s grep limit and the 20,000-entry walk limit.
    /** A SAF document as a search node; [path] is what the other files methods take back. */
    private inner class DocNode(
        private val treeUri: Uri,
        val docId: String,
        override val name: String,
        override val path: String,
        override val isDir: Boolean,
        override val size: Long,
        override val lastModified: Long,
    ) : FsNode {
        override fun children(): List<FsNode> {
            if (!isDir) return emptyList()
            return safChildren(treeUri, docId, if (path.isBlank()) "" else path.trimEnd('/') + "/").sortedBy { it.name }
        }
        override fun open(): java.io.InputStream? = runCatching {
            context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(treeUri, docId))
        }.getOrNull()
    }

    /**
     * The children of one folder in a single provider query. Names "." and ".." (and any with a '/') are dropped, the
     * same names [resolveSaf] refuses, so a hostile provider cannot make a walk hand back a path that escapes.
     */
    private fun safChildren(treeUri: Uri, parentDocId: String, pathPrefix: String): List<DocNode> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val out = ArrayList<DocNode>()
        val cursor = runCatching {
            context.contentResolver.query(childrenUri, SAF_COLUMNS, null, null, null)
        }.getOrNull() ?: return out
        cursor.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1)
                if (name.isNullOrEmpty() || name == "." || name == ".." || name.contains('/')) continue
                val isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                out.add(
                    DocNode(
                        treeUri, c.getString(0), name, pathPrefix + name, isDir,
                        if (isDir || c.isNull(3)) 0 else c.getLong(3),
                        if (c.isNull(4)) 0 else c.getLong(4),
                    ),
                )
            }
        }
        return out
    }

    /** The node `files.read` of [path] would reach: the same SAF walk or Downloads allowlist check. */
    private fun searchRoot(access: FileAccess, app: app.barebone.data.InstalledWebApp, path: String): Pair<FsNode?, BridgeOutcome.Err?> {
        if (access.mode == AccessMode.SAF) {
            val doc = resolveSaf(access.treeUri!!, path)
                ?: return null to BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "path not in granted tree")
            val isDir = doc.isDirectory
            return DocNode(
                access.treeUri.toUri(), DocumentsContract.getDocumentId(doc.uri), doc.name ?: "", path.trim('/'), isDir,
                if (isDir) 0 else doc.length(), doc.lastModified(),
            ) to null
        }
        val file = runCatching { resolveFile(path, access) }.getOrElse {
            return null to BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        if (!file.exists()) return null to BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path not found")
        val allowed = access.roots.map { it.path }
        return FileNode(file) { f -> FilePaths.allowed(f.path, allowed) } to null
    }

    private fun grep(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        val pattern = jsonArg(request.args, "pattern") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "pattern required")
        val context = intArg(request.args, "context") ?: 0
        val max = intArg(request.args, "maxResults") ?: FilesText.GREP_DEFAULT
        if (context !in 0..5) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "context must be 0 to 5")
        if (max < 1) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "maxResults must be 1 or more")
        val opts = FilesText.GrepOptions(
            pattern = pattern,
            regex = boolArg(request.args, "regex") ?: true,
            ignoreCase = boolArg(request.args, "ignoreCase") ?: false,
            glob = jsonArg(request.args, "glob"),
            hidden = boolArg(request.args, "hidden") ?: false,
            maxResults = max.coerceAtMost(FilesText.GREP_CAP),
            context = context,
        )
        val (re, err) = FilesText.compile(opts)
        if (re == null) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, err ?: "invalid pattern")
        val (root, denied) = searchRoot(access, app, path)
        if (root == null) return denied!!
        val r = FilesText.grep(root, opts, re)
        return BridgeOutcome.Ok(
            buildJsonObject {
                put(
                    "matches",
                    buildJsonArray {
                        for (m in r.matches) add(
                            buildJsonObject {
                                put("path", JsonPrimitive(m.path))
                                put("line", JsonPrimitive(m.line))
                                put("text", JsonPrimitive(m.text))
                                if (m.before.isNotEmpty()) put("before", buildJsonArray { m.before.forEach { add(JsonPrimitive(it)) } })
                                if (m.after.isNotEmpty()) put("after", buildJsonArray { m.after.forEach { add(JsonPrimitive(it)) } })
                            },
                        )
                    },
                )
                put("truncated", JsonPrimitive(r.truncated))
            },
        )
    }

    private fun glob(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        val pattern = jsonArg(request.args, "pattern")?.takeIf { it.isNotBlank() }
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "pattern required")
        val max = intArg(request.args, "maxResults") ?: FilesText.GLOB_DEFAULT
        if (max < 1) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "maxResults must be 1 or more")
        val (root, denied) = searchRoot(access, app, path)
        if (root == null) return denied!!
        val r = FilesText.glob(root, pattern, max.coerceAtMost(FilesText.GLOB_CAP), boolArg(request.args, "hidden") ?: false)
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("paths", buildJsonArray { r.paths.forEach { add(JsonPrimitive(it)) } })
                put("truncated", JsonPrimitive(r.truncated))
            },
        )
    }

    private fun edit(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        val oldText = jsonArg(request.args, "oldText") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "oldText required")
        val newText = jsonArg(request.args, "newText") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "newText required")
        val all = boolArg(request.args, "replaceAll") ?: false
        var doc: DocumentFile? = null
        var file: File? = null
        val bytes: ByteArray
        if (access.mode == AccessMode.SAF) {
            doc = resolveSaf(access.treeUri!!, path)
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "path not in granted tree")
            if (!doc.isFile) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not a file")
            if (doc.length() > MAX_READ) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "file larger than 5MB")
            bytes = context.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() }
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not read file")
        } else {
            file = runCatching { resolveFile(path, access) }.getOrElse {
                return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
            }
            if (!file.isFile) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not a file")
            if (file.length() > MAX_READ) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "file larger than 5MB")
            bytes = file.readBytes()
        }
        val text = FilesText.decode(bytes) ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not a UTF-8 text file")
        val done = when (val r = FilesText.edit(text, oldText, newText, all)) {
            is FilesText.Edit.Fail -> return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, r.message)
            is FilesText.Edit.Done -> r
        }
        val out = done.text.toByteArray(Charsets.UTF_8)
        if (out.size > MAX_READ) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "file larger than 5MB")
        if (doc != null) {
            // DEVICE-UNCHECKED (files): SAF has no atomic replace (renameTo cannot overwrite), so a picked folder is
            // rewritten in place with "wt". Check that a provider keeps the old content when the write fails.
            context.contentResolver.openOutputStream(doc.uri, "wt")?.use { it.write(out) }
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not write file")
        } else {
            FilesText.writeAtomic(file!!, out)
        }
        return BridgeOutcome.Ok(buildJsonObject { put("replacements", JsonPrimitive(done.replacements)) })
    }

    private fun append(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        val add = (jsonArg(request.args, "content") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "content required"))
            .toByteArray(Charsets.UTF_8)
        if (access.mode == AccessMode.SAF) {
            val (parent, name) = resolveParentSaf(access.treeUri!!, path)
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "invalid path")
            val existing = parent.findFile(name)
            if (existing != null && !existing.isFile) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not a file")
            val old = existing?.let { e ->
                if (e.length() + add.size > MAX_READ) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "file larger than 5MB")
                context.contentResolver.openInputStream(e.uri)?.use { it.readBytes() }
                    ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not read file")
            } ?: ByteArray(0)
            val target = existing ?: parent.createFile(mimeOf(name), name)
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not create file")
            // Not "wa": many document providers refuse append mode, so read and rewrite like files.write does.
            context.contentResolver.openOutputStream(target.uri, "wt")?.use { it.write(old); it.write(add) }
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not write file")
            return BridgeOutcome.Ok()
        }
        val file = runCatching { resolveFile(path, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        if (file.exists() && !file.isFile) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not a file")
        if ((if (file.exists()) file.length() else 0L) + add.size > MAX_READ) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "file larger than 5MB")
        }
        file.parentFile?.mkdirs()
        file.appendBytes(add)
        return BridgeOutcome.Ok()
    }

    private fun mkdir(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        if (access.mode == AccessMode.SAF) {
            val segments = path.split('/').filter { it.isNotBlank() }
            if (segments.isEmpty() || segments.any { it == "." || it == ".." }) {
                return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "invalid path")
            }
            var current = DocumentFile.fromTreeUri(context, access.treeUri!!.toUri())
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "invalid tree uri")
            for (seg in segments) {
                val next = current.findFile(seg)
                current = when {
                    next == null -> current.createDirectory(seg)
                        ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not create folder")
                    next.isDirectory -> next
                    else -> return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "a file is in the way")
                }
            }
            return BridgeOutcome.Ok()
        }
        val dir = runCatching { resolveFile(path, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        if (dir.exists() && !dir.isDirectory) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "a file is in the way")
        if (!dir.isDirectory && !dir.mkdirs()) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not create folder")
        return BridgeOutcome.Ok()
    }

    private fun write(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        // `content` is UTF-8 text, `data` any bytes; one of them.
        val content = jsonArg(request.args, "content")
        val data = request.args["data"]
        val bytes = when {
            content != null -> content.toByteArray(Charsets.UTF_8)
            data != null -> BridgeBytes.read(data)
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "data must be bytes")
            else -> return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "content or data required")
        }
        if (bytes.size > MAX_READ) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "file larger than 5MB")
        }
        if (access.mode == AccessMode.SAF) {
            val parentInfo = resolveParentSaf(access.treeUri!!, path)
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "invalid path")
            val (parent, name) = parentInfo
            val mime = mimeOf(name)
            val existing = parent.findFile(name)
            val target = existing ?: parent.createFile(mime, name)
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not create file")
            context.contentResolver.openOutputStream(target.uri, "wt")?.use { it.write(bytes) }
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not write file")
            return BridgeOutcome.Ok()
        }
        val file = runCatching { resolveFile(path, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return BridgeOutcome.Ok()
    }

    private fun copy(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val from = jsonArg(request.args, "from") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "from required")
        val to = jsonArg(request.args, "to") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "to required")
        if (access.mode == AccessMode.SAF) {
            val src = resolveSaf(access.treeUri!!, from)
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "from not in granted tree")
            val dstInfo = resolveParentSaf(access.treeUri, to)
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "invalid to path")
            val (parent, name) = dstInfo
            if (src.isDirectory) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "only files can be copied in this folder")
            if (parent.findFile(name) != null) return targetExists()
            val mime = mimeOf(name)
            val out = parent.createFile(mime, name)
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "could not create destination")
            context.contentResolver.openInputStream(src.uri)?.use { input ->
                context.contentResolver.openOutputStream(out.uri)?.use { output ->
                    input.copyTo(output)
                }
            } ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "copy failed")
            return BridgeOutcome.Ok()
        }
        val src = runCatching { resolveFile(from, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        val dst = runCatching { resolveFile(to, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        if (!src.exists()) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not found")
        // Never over something that is there, the same as on the Mac: the app deletes it first when it means to.
        if (dst.exists()) return targetExists()
        if (src.isDirectory && dst.startsWith(src)) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "cannot copy a folder into itself")
        // copyTo makes an empty folder of a folder.
        if (!src.copyRecursively(dst)) return BridgeOutcome.Err(BridgeErrors.FAILED, "could not copy")
        return BridgeOutcome.Ok()
    }

    private fun targetExists() = BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "target already exists")

    private fun move(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val from = jsonArg(request.args, "from") ?: jsonArg(request.args, "path")
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "from required")
        if (isRoot(access, from)) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "from is the shared folder itself")
        // files.rename {path, name}: a new name in the same folder (bridge-catalog.json has the shapes).
        val to = jsonArg(request.args, "to") ?: jsonArg(request.args, "name")?.let { name ->
            val parent = from.substringBeforeLast('/', "")
            if (parent.isEmpty()) name else "$parent/$name"
        } ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "to required")
        if (access.mode == AccessMode.SAF) {
            val src = resolveSaf(access.treeUri!!, from)
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "from not in granted tree")
            val dstInfo = resolveParentSaf(access.treeUri, to)
                ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "invalid to path")
            val (parent, name) = dstInfo
            if (src.parentFile?.uri == parent.uri && src.renameTo(name)) {
                return BridgeOutcome.Ok()
            }
            return copy(access, app, request).let { outcome ->
                if (outcome is BridgeOutcome.Ok) delete(access, app, BridgeRequest(app.id, app.origin, "files.delete", buildJsonObject { put("path", JsonPrimitive(from)) }))
                else outcome
            }
        }
        val src = runCatching { resolveFile(from, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        val dst = runCatching { resolveFile(to, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        // A new spelling of the same name ("a.txt" to "A.txt") finds the file itself.
        if (dst.exists() && !runCatching { java.nio.file.Files.isSameFile(src.toPath(), dst.toPath()) }.getOrDefault(false)) return targetExists()
        if (dst.exists() && src.name != dst.name) {
            // Shared storage ignores the case of names, and renaming a file to itself says yes and changes nothing.
            val between = File(src.parentFile, ".${src.name}.${System.nanoTime()}")
            if (!src.renameTo(between)) return BridgeOutcome.Err(BridgeErrors.FAILED, "could not move or rename")
            if (between.renameTo(dst)) return BridgeOutcome.Ok()
            between.renameTo(src)
            return BridgeOutcome.Err(BridgeErrors.FAILED, "could not move or rename")
        }
        if (!src.renameTo(dst)) return BridgeOutcome.Err(BridgeErrors.FAILED, "could not move or rename")
        return BridgeOutcome.Ok()
    }

    private fun delete(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        if (isRoot(access, path)) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path is the shared folder itself")
        if (access.mode == AccessMode.SAF) {
            val doc = resolveSaf(access.treeUri!!, path)
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "path not in granted tree")
            if (!doc.delete()) return BridgeOutcome.Err(BridgeErrors.FAILED, "could not delete")
            return BridgeOutcome.Ok()
        }
        val file = runCatching { resolveFile(path, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        if (!file.exists()) return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not found")
        if (!file.deleteRecursively()) return BridgeOutcome.Err(BridgeErrors.FAILED, "could not delete")
        return BridgeOutcome.Ok()
    }

    private fun openWith(access: FileAccess, app: app.barebone.data.InstalledWebApp, request: BridgeRequest): BridgeOutcome {
        val path = jsonArg(request.args, "path") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "path required")
        val send = request.method == "files.share"
        if (access.mode == AccessMode.SAF) {
            val doc = resolveSaf(access.treeUri!!, path)
                ?: return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, "path not in granted tree")
            val mime = mimeOf(doc.name ?: "file")
            if (!send && (mime == APK || doc.type == APK)) return APK_REFUSED
            val intent = Intent(if (send) Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
                if (send) {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, doc.uri)
                } else {
                    setDataAndType(doc.uri, mime)
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, doc.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return BridgeOutcome.Ok()
        }
        val file = runCatching { resolveFile(path, access) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.NOT_GRANTED, it.message ?: "path")
        }
        // A file on a memory card is outside the provider's paths.
        val uri = runCatching { FileProvider.getUriForFile(context, "${context.packageName}.files", file) }.getOrElse {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "this file cannot be opened in another app")
        }
        val mime = mimeOf(file.name)
        if (!send && mime == APK) return APK_REFUSED
        val intent = Intent(if (send) Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
            if (send) {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
            } else {
                setDataAndType(uri, mime)
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return BridgeOutcome.Ok()
    }

    private fun mimeOf(name: String): String {
        val ext = name.substringAfterLast('.', "")
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "application/octet-stream"
    }

    companion object {
        private const val MAX_SAVE_BYTES = 5 * 1024 * 1024

        /** Barebone may install its own updates (update/AppUpdate). A web app must not use that to offer the user another app. */
        private const val APK = "application/vnd.android.package-archive"
        private val APK_REFUSED = BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "an app package cannot be opened")
        const val MAX_READ = 5L * 1024 * 1024
        private val SAF_COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
    }
}
