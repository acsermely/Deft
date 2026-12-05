package app.deft.workspace

import app.deft.registry.DeftManifest
import app.deft.registry.DeftManifestParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * A site's `deft-package.json`: every app file with its sha256 and byte size, optionally signed with
 * an ed25519 key. [SiteDownload] fetches the listing, then the manifest and icon for the install
 * sheet, and after the user agrees streams every file to a staging folder; the checks here run on
 * those bytes as they arrive, so a file is only ever kept if it has the listed size and hash.
 */
object DeftPackage {
    private val json = Json { ignoreUnknownKeys = true }

    /** The file list at the root of a site. */
    const val PACKAGE_FILE = "deft-package.json"

    /** Largest `deft-package.json` read. */
    const val MAX_LISTING_BYTES = 1L shl 20

    private val SHA256 = Regex("[0-9a-f]{64}")

    /** One listed file: its sha256 hex and its exact byte length. */
    data class Entry(val sha256: String, val size: Long)

    /** The parsed file list: path to [Entry], and the key it was signed with, or null when unsigned. */
    class Listing(val files: Map<String, Entry>, val publicKey: String?)

    /**
     * What the install sheet needs, known after the small first fetches: the listing, the manifest
     * (checked against its listed hash) and the icon when the manifest names one. Nothing else has
     * been downloaded yet.
     */
    class Verified(
        val id: String,
        /** `manifest.json` as the launcher's own [DeftManifestParser] reads it: what the sheet shows and the pins record. */
        val parsed: DeftManifest,
        val entries: Map<String, Entry>,
        /** The author key the file list is signed with, or null for an unsigned site. */
        val publicKey: String?,
        val version: String,
        /** The caps this package was checked against. */
        val caps: DeftPaths.Caps,
        val manifest: ByteArray,
        val icon: ByteArray?,
    ) {
        val signed: Boolean get() = publicKey != null
        val totalBytes: Long get() = entries.values.sumOf { it.size }
    }

    /** Free space that must stay after an install, so the phone isn't filled to the brim. */
    const val FREE_SPACE_HEADROOM = 256L * 1024 * 1024

    /**
     * Parses `deft-package.json` and checks its signature when it has one. Every listed path must
     * pass the app path rules, so nothing outside the app folder (and nothing under the reserved
     * `/_deft/`, which the site serves for browsers) is ever fetched.
     */
    fun parseListing(raw: ByteArray): Listing {
        val doc = runCatching { json.parseToJsonElement(raw.decodeToString()).jsonObject }
            .getOrElse { throw IllegalArgumentException("$PACKAGE_FILE is not a JSON object") }
        val body = doc["manifest"] as? JsonObject ?: throw IllegalArgumentException("$PACKAGE_FILE has no manifest")
        val publicKey = (doc["publicKey"] as? JsonPrimitive)?.contentOrNull
        val signature = (doc["signature"] as? JsonPrimitive)?.contentOrNull
        if ((publicKey == null) != (signature == null)) {
            throw IllegalArgumentException("$PACKAGE_FILE needs both publicKey and signature, or neither")
        }
        if (publicKey != null && !verifySig(DeftJcs.of(body), signature!!, publicKey)) {
            throw IllegalArgumentException("bad signature")
        }
        val listed = body["files"] as? JsonArray ?: throw IllegalArgumentException("$PACKAGE_FILE has no files")
        val files = LinkedHashMap<String, Entry>()
        for (item in listed) {
            val obj = item as? JsonObject ?: throw IllegalArgumentException("bad file entry")
            val path = (obj["path"] as? JsonPrimitive)?.contentOrNull ?: throw IllegalArgumentException("file missing path")
            val sha = (obj["sha256"] as? JsonPrimitive)?.contentOrNull ?: throw IllegalArgumentException("file missing sha256")
            if (!SHA256.matches(sha)) throw IllegalArgumentException("bad sha256 for $path")
            // The size is inside the signed manifest, so a mirror can't make a file bigger than its author said.
            val sizePrim = obj["size"] as? JsonPrimitive
            val size = sizePrim?.takeIf { !it.isString }?.content?.toLongOrNull()
                ?: throw IllegalArgumentException("file $path needs a size (a whole number of bytes)")
            if (size < 0) throw IllegalArgumentException("bad size for $path")
            // DeftPaths.parse maps "" to the app root, so it would pass the canonical check below.
            if (path.isEmpty()) throw IllegalArgumentException("file with an empty path")
            if (DeftPaths.parse(path).normalized != path) throw IllegalArgumentException("non-canonical path: $path")
            if (files.put(path, Entry(sha, size)) != null) throw IllegalArgumentException("duplicate path: $path")
        }
        // `a.js` next to `a.js/b.png` can't both exist on disk; fail now, not halfway through the download.
        for (path in files.keys) {
            var cut = path.lastIndexOf('/')
            while (cut > 0) {
                val parent = path.substring(0, cut)
                if (parent in files) throw IllegalArgumentException("$parent is both a file and a folder")
                cut = path.lastIndexOf('/', cut - 1)
            }
        }
        if ("manifest.json" !in files) throw IllegalArgumentException("$PACKAGE_FILE does not list manifest.json")
        if (files.size > DeftPaths.active.maxFiles) {
            throw IllegalArgumentException("site has ${files.size} files; the limit is ${DeftPaths.active.maxFiles}")
        }
        return Listing(files, publicKey)
    }

    /**
     * Parses `manifest.json` with [DeftManifestParser], the parser the launcher opens apps with, so a
     * manifest the launcher would refuse is refused here, before the sheet. The id must already be a
     * folder name (the parser allows `[a-z0-9-]{2,40}` only), so an app never installs under a
     * different name than it declares.
     */
    fun parseManifest(manifest: ByteArray): DeftManifest {
        val parsed = try {
            DeftManifestParser.parse(manifest.decodeToString())
        } catch (e: Exception) {
            throw IllegalArgumentException("manifest.json is not valid: ${e.message ?: e.javaClass.simpleName}")
        }
        val slug = try {
            MyAppsStore.requireSlug(parsed.id)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("manifest.json id ${parsed.id} can't be used: ${e.message}")
        }
        if (slug != parsed.id) throw IllegalArgumentException("manifest.json id ${parsed.id} is not a valid folder name")
        return parsed
    }

    /** Whether the manifest declares `storage.large`, which picks the bigger caps. */
    fun declaresLarge(parsed: DeftManifest): Boolean = parsed.capabilities.any { it.first.id == DeftPaths.STORAGE_LARGE_ID }

    /**
     * Whether a package of [listing] may be installed under [caps] with [usableBytes] of free space:
     * the total within the package cap, every file within its per-file cap, and [FREE_SPACE_HEADROOM]
     * left over. Runs on the listed sizes, before any app file is downloaded. [existingBytes] is what an
     * update also needs on disk while it installs: the old project, copied into the new rollback backup,
     * and the old backup, which stays until the new one is built.
     */
    fun requireFits(listing: Listing, caps: DeftPaths.Caps, usableBytes: Long, existingBytes: Long = 0) {
        var total = 0L
        for ((path, entry) in listing.files) {
            DeftPaths.requireContentSize(DeftPaths.parse(path), entry.size, caps.binaryBytes)
            total += entry.size
        }
        if (total > caps.packageBytes) throw IllegalArgumentException("app larger than ${formatSize(caps.packageBytes)}")
        if (total + existingBytes + FREE_SPACE_HEADROOM > usableBytes) {
            throw IllegalArgumentException(
                "not enough free space: needs ${formatSize(total + existingBytes)} plus ${formatSize(FREE_SPACE_HEADROOM)} spare",
            )
        }
    }

    /**
     * Builds the sheet's [Verified] from the checked [listing], the raw [manifest] bytes (parsed by
     * [parseManifest]) and the optional [icon]. The manifest's hash was checked on the way in.
     */
    fun verified(listing: Listing, manifest: ByteArray, icon: ByteArray?, caps: DeftPaths.Caps): Verified {
        val parsed = parseManifest(manifest)
        return Verified(
            id = parsed.id,
            parsed = parsed,
            entries = LinkedHashMap(listing.files),
            publicKey = listing.publicKey,
            version = parsed.version,
            caps = caps,
            manifest = manifest,
            icon = icon,
        )
    }

    /** A top-level string field of `manifest.json`, or null. */
    fun manifestString(manifest: ByteArray, key: String): String? =
        runCatching { (json.parseToJsonElement(manifest.decodeToString()).jsonObject[key] as? JsonPrimitive)?.contentOrNull }
            .getOrNull()

    /**
     * Copies [input] to [out] while checking it against [entry]: refuses as soon as more than the listed
     * number of bytes arrives, refuses a shorter body, and refuses a wrong sha256. [onBytes] sees each
     * chunk size as it is written. Nothing is held in memory beyond one buffer.
     */
    fun copyVerified(
        input: java.io.InputStream,
        entry: Entry,
        path: String,
        out: java.io.OutputStream,
        onBytes: (Int) -> Unit = {},
    ) {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > entry.size) throw IllegalArgumentException("$path is larger than listed")
            digest.update(buf, 0, n)
            out.write(buf, 0, n)
            onBytes(n)
        }
        if (total < entry.size) throw IllegalArgumentException("$path is shorter than listed")
        if (hex(digest.digest()) != entry.sha256) throw IllegalArgumentException("hash mismatch $path")
    }

    /** [copyVerified] into memory, for the few small files the sheet needs. */
    fun readVerified(input: java.io.InputStream, entry: Entry, path: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(entry.size.coerceAtMost(1L shl 20).toInt())
        copyVerified(input, entry, path, out)
        return out.toByteArray()
    }

    /** `12.4 MB`, `830 kB`, `12 B`: decimal units like Android's own file sizes. */
    fun formatSize(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        var value = bytes / 1000.0
        val units = arrayOf("kB", "MB", "GB", "TB")
        var i = 0
        while (value >= 1000 && i < units.size - 1) {
            value /= 1000
            i++
        }
        return (if (value >= 100) "%.0f %s" else "%.1f %s").format(java.util.Locale.ROOT, value, units[i])
    }

    /**
     * Compares `major.minor.patch[-pre]` versions. A pre-release sorts before its release.
     * Unparseable parts count as 0, so a malformed version can never look newer than a real one.
     */
    fun compareVersions(a: String, b: String): Int {
        fun core(v: String) = v.substringBefore('+').substringBefore('-').split('.')
            .map { it.toIntOrNull() ?: 0 }.let { it + List((3 - it.size).coerceAtLeast(0)) { 0 } }
        val ca = core(a)
        val cb = core(b)
        for (i in 0 until maxOf(ca.size, cb.size)) {
            val d = ca.getOrElse(i) { 0 }.compareTo(cb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        val pa = a.substringBefore('+').contains('-')
        val pb = b.substringBefore('+').contains('-')
        return when {
            pa == pb -> 0
            pa -> -1
            else -> 1
        }
    }

    /** A same-key update may not go back to an older version. */
    fun requireNotDowngrade(previous: String?, incoming: String) {
        if (previous != null && compareVersions(incoming, previous) < 0) {
            throw IllegalArgumentException("downgrade rejected: installed $previous, package $incoming")
        }
    }

    /** Marks the old folder parked by [swapInto]: `<project folder name>.retired-<staged folder name>`, in the staging folder. */
    private const val RETIRED_MARK = ".retired-"

    /**
     * The swap: move the already staged folder [staged] into [dir]. [beforeSwap] runs first; if it or
     * anything before the final move fails, [dir] is untouched, byte for byte. The old folder is parked
     * next to [staged] and moved back if the final move fails. [staged] is gone afterwards either way.
     * The parked folder's name carries [dir]'s name, so [recoverRetired] can put it back if the process
     * dies between the two renames.
     */
    fun swapInto(staged: java.io.File, dir: java.io.File, beforeSwap: () -> Unit = {}) {
        val retired = java.io.File(staged.parentFile, "${dir.name}$RETIRED_MARK${staged.name}")
        try {
            beforeSwap()
            dir.parentFile?.mkdirs()
            if (dir.exists() && !dir.renameTo(retired)) throw IllegalStateException("could not move the old version aside")
            if (!staged.renameTo(dir)) {
                retired.takeIf { it.exists() }?.renameTo(dir)
                throw IllegalStateException("could not move the new version into place")
            }
            retired.deleteRecursively()
        } finally {
            staged.deleteRecursively()
        }
    }

    /**
     * Undoes a [swapInto] the process died in. A parked old folder in [stagingRoot] whose project
     * folder under [projectRoot] is missing is the only copy of that app, so it moves back; one whose
     * folder exists belongs to a swap that finished, and is deleted. Returns the folder names restored.
     * Run at startup, before anything else touches staging.
     */
    fun recoverRetired(stagingRoot: java.io.File, projectRoot: java.io.File): List<String> {
        val restored = mutableListOf<String>()
        for (parked in stagingRoot.listFiles().orEmpty()) {
            if (RETIRED_MARK !in parked.name) continue
            val name = parked.name.substringBefore(RETIRED_MARK)
            val dir = java.io.File(projectRoot, name)
            if (dir.exists()) parked.deleteRecursively() else if (name.isNotEmpty() && parked.renameTo(dir)) restored += name
        }
        return restored
    }

    /** Download folders older than [maxAgeMillis] left behind by an install that never finished. */
    fun deleteStaleDownloads(stagingRoot: java.io.File, maxAgeMillis: Long = 24L * 3600 * 1000, now: Long = System.currentTimeMillis()) {
        stagingRoot.listFiles()?.filter { it.name.startsWith("download-") && now - it.lastModified() > maxAgeMillis }
            ?.forEach { it.deleteRecursively() }
    }

    /** Once an app has a pinned key, every update must be signed with that key. */
    fun requireSameKey(previous: String?, next: String?) {
        if (previous != null && next == null) throw IllegalArgumentException("unsigned update to a signed app")
        if (previous != null && previous != next) {
            throw IllegalArgumentException("wrong key on update")
        }
    }

    /**
     * The file in [dest] for the listed [path], with its folders made. [path] already passed
     * [DeftPaths.parse]; the canonical-path check is the last guard against writing outside [dest].
     */
    fun stageFile(dest: java.io.File, path: String): java.io.File {
        val out = java.io.File(dest, DeftPaths.parse(path).normalized)
        if (!out.canonicalPath.startsWith(dest.canonicalPath + java.io.File.separator)) {
            throw IllegalArgumentException("path escapes the app folder: $path")
        }
        out.parentFile?.mkdirs()
        return out
    }

    /** The staged folder holds exactly the listed files, each of the listed length, and no symlinks. */
    fun requireStaged(entries: Map<String, Entry>, dir: java.io.File) {
        val seen = HashSet<String>()
        for (f in dir.walkTopDown()) {
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
                throw IllegalArgumentException("symlinks are not allowed: ${f.name}")
            }
            if (!f.isFile) continue
            val rel = f.relativeTo(dir).invariantSeparatorsPath
            val entry = entries[rel] ?: throw IllegalArgumentException("extra file $rel")
            if (f.length() != entry.size) throw IllegalArgumentException("$rel is not the listed size")
            seen += rel
        }
        for (path in entries.keys) if (path !in seen) throw IllegalArgumentException("missing $path")
    }

    private fun verifySig(payload: String, signatureB64: String, publicB64: String): Boolean =
        runCatching {
            val key = KeyFactory.getInstance("Ed25519").generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(publicB64)),
            )
            val sig = Signature.getInstance("Ed25519")
            sig.initVerify(key)
            sig.update(payload.toByteArray())
            sig.verify(Base64.getDecoder().decode(signatureB64))
        }.getOrDefault(false)

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
