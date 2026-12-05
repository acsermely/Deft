package app.deft.workspace

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64

class DeftPackageTest {
    private val keys: KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val otherKeys: KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    @Test
    fun signedListingParsesWithSizes() {
        val files = appFiles()
        val listing = DeftPackage.parseListing(signedListing(files, keys))
        assertEquals(pub(keys), listing.publicKey)
        assertEquals(files.keys, listing.files.keys)
        assertEquals(files.getValue("index.html").size.toLong(), listing.files.getValue("index.html").size)
        assertEquals(sha(files.getValue("index.html")), listing.files.getValue("index.html").sha256)
        val v = DeftPackage.verified(listing, files.getValue("manifest.json"), null, DeftPaths.normalCaps())
        assertEquals("notes", v.id)
        assertEquals("1.0.0", v.version)
        assertTrue(v.signed)
        assertEquals(files.values.sumOf { it.size.toLong() }, v.totalBytes)
    }

    @Test
    fun unsignedListingHasNoKey() {
        val listing = DeftPackage.parseListing(unsignedListing(appFiles()))
        assertNull(listing.publicKey)
        val v = DeftPackage.verified(listing, appFiles().getValue("manifest.json"), null, DeftPaths.normalCaps())
        assertFalse(v.signed)
        assertNull(v.publicKey)
    }

    @Test
    fun listingSizeIsRequiredAndMustBeAWholeNonNegativeNumber() {
        fun listingWith(size: kotlinx.serialization.json.JsonElement?): ByteArray = doc(
            buildJsonObject {
                put("deft", 1)
                put("files", buildJsonArray {
                    add(buildJsonObject {
                        put("path", "manifest.json")
                        put("sha256", sha("{}".toByteArray()))
                        if (size != null) put("size", size)
                    })
                })
            },
            null,
            null,
        )
        assertRejects("needs a size") { DeftPackage.parseListing(listingWith(null)) }
        assertRejects("needs a size") { DeftPackage.parseListing(listingWith(JsonPrimitive("12"))) }
        assertRejects("needs a size") { DeftPackage.parseListing(listingWith(JsonPrimitive(1.5))) }
        assertRejects("needs a size") { DeftPackage.parseListing(listingWith(JsonPrimitive(true))) }
        assertRejects("bad size") { DeftPackage.parseListing(listingWith(JsonPrimitive(-1))) }
        assertEquals(0L, DeftPackage.parseListing(listingWith(JsonPrimitive(0))).files.getValue("manifest.json").size)
    }

    @Test
    fun badSignatureIsRejected() {
        val files = appFiles()
        val b = body(hashes(files))
        assertRejects("bad signature") { DeftPackage.parseListing(doc(b, pub(keys), sign(otherKeys, b))) }
    }

    @Test
    fun publicKeyAndSignatureMustComeTogether() {
        val b = body(hashes(appFiles()))
        assertRejects("needs both") { DeftPackage.parseListing(doc(b, pub(keys), null)) }
        assertRejects("needs both") { DeftPackage.parseListing(doc(b, null, sign(keys, b))) }
    }

    @Test
    fun streamedFileMustMatchSizeAndHash() {
        val body = "hello world".toByteArray()
        val entry = DeftPackage.Entry(sha(body), body.size.toLong())
        val out = java.io.ByteArrayOutputStream()
        var seen = 0L
        DeftPackage.copyVerified(body.inputStream(), entry, "a.txt", out) { seen += it }
        assertEquals("hello world", out.toString())
        assertEquals(body.size.toLong(), seen)
        assertEquals("hello world", DeftPackage.readVerified(body.inputStream(), entry, "a.txt").decodeToString())

        // One byte too many is refused before it is written.
        val tooLong = java.io.ByteArrayOutputStream()
        assertRejects("larger than listed") { DeftPackage.copyVerified((body + 1).inputStream(), entry, "a.txt", tooLong) }
        assertTrue(tooLong.size() <= body.size)
        assertRejects("shorter than listed") { DeftPackage.readVerified(body.copyOf(body.size - 1).inputStream(), entry, "a.txt") }
        assertRejects("hash mismatch a.txt") {
            DeftPackage.readVerified("hello_world".toByteArray().inputStream(), entry, "a.txt")
        }
        // An empty file has the empty hash and size 0.
        val empty = DeftPackage.Entry(sha(ByteArray(0)), 0)
        assertEquals(0, DeftPackage.readVerified(ByteArray(0).inputStream(), empty, "e.txt").size)
        assertRejects("larger than listed") { DeftPackage.readVerified(byteArrayOf(1).inputStream(), empty, "e.txt") }
    }

    @Test
    fun requireFitsChecksTotalPerFileAndFreeSpace() {
        val caps = DeftPaths.Caps(packageBytes = 1000, binaryBytes = 400)
        val free = 10L * DeftPackage.FREE_SPACE_HEADROOM
        fun listing(vararg e: Pair<String, Long>) = DeftPackage.Listing(
            e.associate { (path, size) -> path to DeftPackage.Entry("0".repeat(64), size) },
            null,
        )
        DeftPackage.requireFits(listing("manifest.json" to 100, "a.png" to 400, "b.png" to 400), caps, free)
        assertRejects("app larger than") {
            DeftPackage.requireFits(listing("manifest.json" to 100, "a.png" to 400, "b.png" to 400, "c.png" to 101), caps, free)
        }
        assertRejects("binary asset exceeds") { DeftPackage.requireFits(listing("manifest.json" to 10, "a.png" to 401), caps, free) }
        assertRejects("text file exceeds") {
            DeftPackage.requireFits(listing("manifest.json" to DeftPaths.active.maxTextBytes + 1), DeftPaths.Caps(10_000_000, 400), free)
        }
        val total = 600L
        DeftPackage.requireFits(listing("manifest.json" to total), caps, total + DeftPackage.FREE_SPACE_HEADROOM)
        assertRejects("not enough free space: needs") {
            DeftPackage.requireFits(listing("manifest.json" to total), caps, total + DeftPackage.FREE_SPACE_HEADROOM - 1)
        }
    }

    @Test
    fun sizesFormatInDecimalUnits() {
        assertEquals("0 B", DeftPackage.formatSize(0))
        assertEquals("999 B", DeftPackage.formatSize(999))
        assertEquals("1.0 kB", DeftPackage.formatSize(1000))
        assertEquals("12.4 MB", DeftPackage.formatSize(12_400_000))
        assertEquals("250 MB", DeftPackage.formatSize(250_000_000))
        assertEquals("2.1 GB", DeftPackage.formatSize(2_147_483_648))
    }

    @Test
    fun stagedFolderMustMatchTheListing() {
        val root = Files.createTempDirectory("deft-staged").toFile()
        try {
            val files = appFiles()
            val entries = DeftPackage.parseListing(unsignedListing(files)).files
            for ((path, body) in files) DeftPackage.stageFile(root, path).writeBytes(body)
            DeftPackage.requireStaged(entries, root)

            File(root, "extra.html").writeText("x")
            assertRejects("extra file extra.html") { DeftPackage.requireStaged(entries, root) }
            File(root, "extra.html").delete()
            File(root, "index.html").writeText("<p>longer than listed</p>")
            assertRejects("not the listed size") { DeftPackage.requireStaged(entries, root) }
            File(root, "index.html").delete()
            assertRejects("missing index.html") { DeftPackage.requireStaged(entries, root) }
            assertRejects("invalid path") { DeftPackage.stageFile(root, "a/../../x.js") }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun listingRejectsHostilePaths() {
        val files = appFiles()
        for (bad in listOf("../x.js", "_deft/v1/base.css", "Main.JS", ".hidden.js", "evil.exe")) {
            val entries = hashes(files) + Triple(bad, sha("x".toByteArray()), 1L)
            assertThrows(bad, IllegalArgumentException::class.java) {
                DeftPackage.parseListing(unsignedListingOf(entries))
            }
        }
    }

    @Test
    fun listingRejectsDuplicatePathBadHashAndMissingManifest() {
        val files = appFiles()
        val dup = hashes(files) + Triple("index.html", sha("again".toByteArray()), 5L)
        assertRejects("duplicate path") { DeftPackage.parseListing(unsignedListingOf(dup)) }

        val badSha = listOf(hashes(files).first(), Triple("index.html", "NOTHEX", 1L))
        assertRejects("bad sha256") { DeftPackage.parseListing(unsignedListingOf(badSha)) }

        val noManifest = hashes(files).filter { it.first == "index.html" }
        assertRejects("does not list manifest.json") { DeftPackage.parseListing(unsignedListingOf(noManifest)) }
    }

    @Test
    fun requireSameKeyPinsSignedApps() {
        val a = pub(keys)
        val b = pub(otherKeys)
        DeftPackage.requireSameKey(null, a)
        DeftPackage.requireSameKey(null, null)
        DeftPackage.requireSameKey(a, a)
        assertRejects("unsigned update to a signed app") { DeftPackage.requireSameKey(a, null) }
        assertRejects("wrong key on update") { DeftPackage.requireSameKey(a, b) }
    }

    @Test
    fun versionsCompareAndDowngradesAreRejected() {
        assertTrue(DeftPackage.compareVersions("1.2.0", "1.10.0") < 0)
        assertTrue(DeftPackage.compareVersions("2.0.0", "1.99.99") > 0)
        assertTrue(DeftPackage.compareVersions("1.0.0-beta", "1.0.0") < 0)
        assertEquals(0, DeftPackage.compareVersions("1.0", "1.0.0"))
        assertTrue(DeftPackage.compareVersions("garbage", "0.0.1") < 0)
        DeftPackage.requireNotDowngrade(null, "0.1.0")
        DeftPackage.requireNotDowngrade("1.0.0", "1.0.0")
        DeftPackage.requireNotDowngrade("1.0.0", "1.0.1")
        assertThrows(IllegalArgumentException::class.java) { DeftPackage.requireNotDowngrade("1.2.0", "1.1.9") }
    }

    @Test
    fun manifestIsParsedByTheLauncherParser() {
        val parsed = DeftPackage.parseManifest(manifestJson())
        assertEquals("notes", parsed.id)
        assertEquals("1.0.0", parsed.version)
        assertFalse(DeftPackage.declaresLarge(parsed))
        val large = buildJsonArray {
            add(buildJsonObject { put("id", "storage.large"); put("reason", "keeps offline map tiles") })
        }
        assertTrue(DeftPackage.declaresLarge(DeftPackage.parseManifest(manifestJson(capabilities = large))))
        val other = buildJsonArray {
            add(buildJsonObject { put("id", "camera"); put("reason", "takes the photos you attach") })
        }
        assertFalse(DeftPackage.declaresLarge(DeftPackage.parseManifest(manifestJson(capabilities = other))))
    }

    @Test
    fun manifestTheLauncherWouldRefuseIsRefused() {
        assertRejects("manifest.json is not valid") { DeftPackage.parseManifest("not json".toByteArray()) }
        // The old lenient read accepted capabilities as bare strings; the launcher's parser does not.
        val asStrings = buildJsonArray { add(JsonPrimitive("storage.large")) }
        assertRejects("manifest.json is not valid") { DeftPackage.parseManifest(manifestJson(capabilities = asStrings)) }
        // Ids that would have been rewritten into another folder name (Foo_Bar -> foobar) are refused instead.
        assertRejects("id must be") { DeftPackage.parseManifest(manifestJson(id = "Foo_Bar")) }
        assertRejects("reserved") { DeftPackage.parseManifest(manifestJson(id = "home")) }
        assertRejects("missing id") { DeftPackage.parseManifest("""{"deft":1,"name":"x"}""".toByteArray()) }
    }

    @Test
    fun listingRejectsEmptyPathAndFilePrefixes() {
        val files = appFiles()
        val empty = hashes(files) + Triple("", sha("x".toByteArray()), 1L)
        assertRejects("empty path") { DeftPackage.parseListing(unsignedListingOf(empty)) }
        for (extra in listOf("a.js/b.png", "a.js/c/d.png")) {
            val entries = hashes(files) + Triple("a.js", sha("x".toByteArray()), 1L) + Triple(extra, sha("y".toByteArray()), 1L)
            assertRejects("both a file and a folder") { DeftPackage.parseListing(unsignedListingOf(entries)) }
        }
        // A shared folder is fine.
        val ok = hashes(files) + Triple("img/a.png", sha("x".toByteArray()), 1L) + Triple("img/b.png", sha("y".toByteArray()), 1L)
        DeftPackage.parseListing(unsignedListingOf(ok))
    }

    @Test
    fun updateNeedsRoomForTheOldProjectAndBackupToo() {
        val listing = DeftPackage.Listing(mapOf("art/big.png" to DeftPackage.Entry("0".repeat(64), 10_000_000L)), null)
        val caps = DeftPaths.normalCaps()
        val spare = DeftPackage.FREE_SPACE_HEADROOM
        DeftPackage.requireFits(listing, caps, 10_000_000L + spare)
        assertRejects("not enough free space: needs 30.0 MB plus") {
            DeftPackage.requireFits(listing, caps, 10_000_000L + 20_000_000L + spare - 1, existingBytes = 20_000_000L)
        }
        DeftPackage.requireFits(listing, caps, 10_000_000L + 20_000_000L + spare, existingBytes = 20_000_000L)
    }

    @Test
    fun largeBinaryNeedsStorageLargeCaps() {
        val big = ByteArray((DeftPaths.MAX_BINARY_BYTES + 1).toInt())
        val large = buildJsonArray { add(JsonPrimitive("storage.large")) }
        val files = mapOf("manifest.json" to manifestJson(capabilities = large), "art/map.png" to big)
        val listing = DeftPackage.parseListing(unsignedListing(files))
        val free = 8L * 1024 * 1024 * 1024
        assertRejects("binary asset exceeds") { DeftPackage.requireFits(listing, DeftPaths.normalCaps(), free) }
        DeftPackage.requireFits(listing, DeftPaths.largeCaps(free), free)
    }

    /** The asset pack hashes live in manifest.json, which the signed file list covers. */
    @Test
    fun assetPackHashesAreCoveredBySignature() {
        val pack = """[{"name":"maps","url":"https://cdn.example.com/m@1.0.0/m.zip",""" +
            """"sha256":"${"a".repeat(64)}","size":10}]"""
        val manifest = manifestJson(assetPacks = pack)
        val listing = DeftPackage.parseListing(signedListing(mapOf("manifest.json" to manifest), keys))
        val entry = listing.files.getValue("manifest.json")
        DeftPackage.readVerified(manifest.inputStream(), entry, "manifest.json")
        val swapped = manifestJson(assetPacks = pack.replace("a".repeat(64), "b".repeat(64)))
        assertRejects("hash mismatch manifest.json") { DeftPackage.readVerified(swapped.inputStream(), entry, "manifest.json") }
    }

    @Test
    fun failureBeforeSwapLeavesOldAppUntouched() {
        val root = Files.createTempDirectory("deft-swap").toFile()
        try {
            val dir = File(root, "notes").apply { mkdirs() }
            File(dir, "manifest.json").writeBytes(manifestJson())
            File(dir, "index.html").writeText("<p>old</p>")
            val before = snapshot(dir)
            val staging = File(root, "staging").apply { mkdirs() }
            fun staged(): File = File(staging, "download-${System.nanoTime()}").also {
                it.mkdirs()
                File(it, "manifest.json").writeBytes(manifestJson(version = "2.0.0"))
                File(it, "index.html").writeText("<p>new</p>")
            }

            val failing = staged()
            assertThrows(IllegalStateException::class.java) {
                DeftPackage.swapInto(failing, dir) { throw IllegalStateException("lint said no") }
            }
            assertEquals(before, snapshot(dir))
            assertTrue(staging.listFiles().orEmpty().isEmpty())

            DeftPackage.swapInto(staged(), dir)
            assertEquals("<p>new</p>", File(dir, "index.html").readText())
            assertTrue(staging.listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun interruptedSwapIsRestoredOrCleanedUp() {
        val root = Files.createTempDirectory("deft-recover").toFile()
        try {
            val projects = File(root, "projects").apply { mkdirs() }
            val staging = File(root, "staging").apply { mkdirs() }
            // Died after the old folder was parked and before the new one moved in: parked copy is the only one.
            File(staging, "notes.retired-download-1").apply { mkdirs() }.also { File(it, "index.html").writeText("<p>old</p>") }
            // Died after both renames: the project exists, the parked copy is garbage.
            File(staging, "clock.retired-download-2").apply { mkdirs() }
            File(projects, "clock").apply { mkdirs() }.also { File(it, "index.html").writeText("<p>new</p>") }
            val unrelated = File(staging, "download-3").apply { mkdirs() }

            assertEquals(listOf("notes"), DeftPackage.recoverRetired(staging, projects))
            assertEquals("<p>old</p>", File(projects, "notes/index.html").readText())
            assertEquals("<p>new</p>", File(projects, "clock/index.html").readText())
            assertEquals(listOf(unrelated.name), staging.listFiles().orEmpty().map { it.name })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun staleDownloadFoldersAreDeleted() {
        val root = Files.createTempDirectory("deft-stale").toFile()
        try {
            val old = File(root, "download-1").apply { mkdirs() }
            val fresh = File(root, "download-2").apply { mkdirs() }
            val other = File(root, "keep-me").apply { mkdirs() }
            val now = System.currentTimeMillis()
            old.setLastModified(now - 25L * 3600 * 1000)
            other.setLastModified(now - 25L * 3600 * 1000)
            DeftPackage.deleteStaleDownloads(root, now = now)
            assertFalse(old.exists())
            assertTrue(fresh.exists())
            assertTrue(other.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private companion object {
        const val HTML = "<p>hi</p>"
    }

    private fun appFiles(version: String = "1.0.0"): Map<String, ByteArray> = mapOf(
        "manifest.json" to manifestJson(version = version),
        "index.html" to HTML.toByteArray(),
    )

    private fun manifestJson(
        id: String = "notes",
        version: String = "1.0.0",
        capabilities: JsonArray? = null,
        assetPacks: String? = null,
    ): ByteArray = buildJsonObject {
        put("deft", 1)
        put("id", id)
        put("name", "Notes")
        put("version", version)
        if (capabilities != null) put("capabilities", capabilities)
        if (assetPacks != null) put("assetPacks", Json.parseToJsonElement(assetPacks))
    }.toString().toByteArray()

    /** (path, sha256, size) of each file, the three fields of a listing entry. */
    private fun hashes(files: Map<String, ByteArray>): List<Triple<String, String, Long>> =
        files.map { (path, bytes) -> Triple(path, sha(bytes), bytes.size.toLong()) }

    /** The signed part of deft-package.json: `{"deft":1,"files":[{"path","sha256"}...]}`. */
    private fun body(entries: List<Triple<String, String, Long>>): JsonObject = buildJsonObject {
        put("deft", 1)
        put("files", buildJsonArray {
            entries.forEach { (path, hash, size) ->
                add(buildJsonObject { put("path", path); put("sha256", hash); put("size", size) })
            }
        })
    }

    private fun doc(body: JsonObject, publicKey: String?, signature: String?): ByteArray = buildJsonObject {
        put("manifest", body)
        if (publicKey != null) put("publicKey", publicKey)
        if (signature != null) put("signature", signature)
    }.toString().toByteArray()

    private fun unsignedListing(files: Map<String, ByteArray>): ByteArray = unsignedListingOf(hashes(files))

    private fun unsignedListingOf(entries: List<Triple<String, String, Long>>): ByteArray = doc(body(entries), null, null)

    private fun signedListing(files: Map<String, ByteArray>, signer: KeyPair): ByteArray {
        val b = body(hashes(files))
        return doc(b, pub(signer), sign(signer, b))
    }

    private fun sign(signer: KeyPair, body: JsonObject): String {
        val s = Signature.getInstance("Ed25519")
        s.initSign(signer.private)
        s.update(DeftJcs.of(body).toByteArray())
        return Base64.getEncoder().encodeToString(s.sign())
    }

    private fun pub(pair: KeyPair): String = Base64.getEncoder().encodeToString(pair.public.encoded)

    private fun snapshot(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to sha(it.readBytes()) }

    private fun assertRejects(message: String, block: () -> Unit) {
        val err = assertThrows(IllegalArgumentException::class.java, block)
        assertTrue("expected '$message' in: ${err.message}", err.message.orEmpty().contains(message))
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
