package app.barebone.workspace

import app.barebone.TestProviders
import app.barebone.registry.BareboneManifestParser
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AppBundleTest {
    init {
        TestProviders.install()
    }

    @get:Rule val tmp = TemporaryFolder()

    private var savedLimits = BarebonePaths.active

    @Before
    fun saveLimits() {
        savedLimits = BarebonePaths.active
    }

    @After
    fun restoreLimits() {
        BarebonePaths.active = savedLimits
    }

    private fun manifest(id: String = "notes", name: String = "Notes", caps: String = "[]", version: Int = 1) =
        """{"barebone":$version,"id":"$id","name":"$name","version":"0.1.0","profile":"myapp","start_url":"./index.html","capabilities":$caps}"""

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun bundle(vararg extra: Pair<String, ByteArray>): ByteArray = zipOf(
        "manifest.json" to manifest().toByteArray(),
        "index.html" to "<!doctype html>".toByteArray(),
        "js/app.js" to "console.log(1)".toByteArray(),
        *extra,
    )

    /** Reads [bytes] as a bundle into a fresh folder; returns the unpacked result. */
    private fun read(bytes: ByteArray): AppBundle.Unpacked {
        val scratch = tmp.newFolder()
        return AppBundle.read(ByteArrayInputStream(bytes), scratch, File(tmp.newFolder(), "into"))
    }

    /** The one-sentence refusal for [bytes]; fails the test when the file is accepted. */
    private fun refusal(bytes: ByteArray): String {
        try {
            read(bytes)
        } catch (e: AppBundle.Refused) {
            return e.message.orEmpty()
        }
        fail("the bundle should have been refused")
        return ""
    }

    private fun folderWith(name: String, files: Map<String, ByteArray>): File {
        val folder = File(tmp.newFolder(), name)
        for ((rel, bytes) in files) File(folder, rel).apply { parentFile?.mkdirs(); writeBytes(bytes) }
        return folder
    }

    @Test
    fun roundTripKeepsBinaryFilesAndWritesSampleForDesktop() {
        val png = ByteArray(3000) { (it * 31 % 256).toByte() }
        val folder = folderWith(
            "notes",
            mapOf(
                "manifest.json" to manifest(caps = """[{"id":"location","reason":"Shows where the notes were written."}]""").toByteArray(),
                "index.html" to "<!doctype html><title>Notes</title>".toByteArray(),
                "js/app.js" to "export const x = 1;\n".toByteArray(),
                "img/icon.png" to png,
            ),
        )
        val out = ByteArrayOutputStream()
        AppBundle.write(folder, out)
        val bytes = out.toByteArray()

        // The sample for the desktop side: written where the Gradle unit tests run (the app module folder).
        val sample = File("build/test-bundle/sample.barebone")
        sample.parentFile?.mkdirs()
        sample.writeBytes(bytes)

        val unpacked = read(bytes)
        assertEquals("notes", unpacked.slug)
        assertEquals("Notes", unpacked.name)
        assertEquals(listOf("location"), unpacked.manifest.capabilities.map { it.first.id })
        assertArrayEquals(png, File(unpacked.folder, "img/icon.png").readBytes())
        assertEquals("export const x = 1;\n", File(unpacked.folder, "js/app.js").readText())
    }

    /** `from-linux.barebone` was written by the desktop's `barebone export` from the sample the test above writes. */
    @Test
    fun readsAFileTheDesktopWrote() {
        val bytes = javaClass.getResourceAsStream("/bundle/from-linux.barebone")!!.use { it.readBytes() }
        val unpacked = read(bytes)
        assertEquals("notes", unpacked.slug)
        assertEquals("Notes", unpacked.name)
        assertEquals(3000L, File(unpacked.folder, "img/icon.png").length())
        assertTrue(File(unpacked.folder, "js/app.js").isFile)
    }

    @Test
    fun writesManifestFirstThenSortedAndSkipsPathsThatDoNotParse() {
        val folder = folderWith(
            "notes",
            mapOf(
                "manifest.json" to manifest().toByteArray(),
                "z.js" to "z".toByteArray(),
                "a/b.js" to "b".toByteArray(),
                "index.html" to "i".toByteArray(),
                ".secret" to "nope".toByteArray(),
            ),
        )
        val out = ByteArrayOutputStream()
        AppBundle.write(folder, out)
        val names = zipNames(out.toByteArray())
        assertEquals(listOf("manifest.json", "a/b.js", "index.html", "z.js"), names)
    }

    private fun zipNames(bytes: ByteArray): List<String> {
        val zin = java.util.zip.ZipInputStream(ByteArrayInputStream(bytes))
        val names = mutableListOf<String>()
        while (true) {
            names += zin.nextEntry?.name ?: break
        }
        return names
    }

    @Test
    fun refusesFileThatIsNotAZip() {
        assertTrue(refusal("hello, this is text".toByteArray()).contains("not a Barebone app file"))
    }

    @Test
    fun refusesMissingRootManifest() {
        val bytes = zipOf("index.html" to "x".toByteArray(), "sub/manifest.json" to manifest().toByteArray())
        assertTrue(refusal(bytes).contains("no manifest.json at its top level"))
    }

    @Test
    fun refusesParentPath() {
        assertTrue(refusal(bundle("../escape.js" to "x".toByteArray())).contains("path Barebone does not allow"))
    }

    @Test
    fun refusesUppercasePath() {
        assertTrue(refusal(bundle("js/App.js" to "x".toByteArray())).contains("lowercase"))
    }

    @Test
    fun refusesRuntimeFolder() {
        assertTrue(refusal(bundle("_barebone/evil.js" to "x".toByteArray())).contains("reserved for the Barebone runtime"))
    }

    @Test
    fun refusesNonNormalPath() {
        assertTrue(refusal(bundle("js//double.js" to "x".toByteArray())).contains("normal form"))
    }

    @Test
    fun refusesDuplicatePath() {
        // ZipOutputStream will not write two entries with one name, so write two of equal length and rename the second.
        val raw = bundle("aa/one.js" to "1".toByteArray(), "aa/two.js" to "2".toByteArray())
        val patched = String(raw, Charsets.ISO_8859_1).replace("aa/two.js", "aa/one.js").toByteArray(Charsets.ISO_8859_1)
        assertTrue(refusal(patched).contains("twice"))
    }

    @Test
    fun refusesTooManyFiles() {
        val entries = (0..BarebonePaths.active.maxFiles).map { "f$it.js" to "x".toByteArray() }
        val bytes = zipOf("manifest.json" to manifest().toByteArray(), *entries.toTypedArray())
        assertTrue(refusal(bytes).contains("more than ${BarebonePaths.active.maxFiles} files"))
    }

    @Test
    fun refusesFileThatExpandsPastItsCap() {
        // Compresses to a few hundred bytes; the cap is counted while it is decompressed, so the headers do not matter.
        val big = ByteArray(BarebonePaths.active.maxTextBytes.toInt() + 10)
        assertTrue(refusal(bundle("js/big.js" to big)).contains("larger than"))
    }

    @Test
    fun refusesWhenTheTotalIsTooLarge() {
        BarebonePaths.active = BarebonePaths.defaultLimits().copy(maxPackageBytes = 10_000)
        val bytes = bundle("js/more.js" to ByteArray(20_000))
        assertTrue(refusal(bytes).contains("once unpacked"))
    }

    @Test
    fun refusesUnknownCapability() {
        val bytes = zipOf(
            "manifest.json" to manifest(caps = """[{"id":"nope.thing","reason":"A reason long enough to pass."}]""").toByteArray(),
            "index.html" to "x".toByteArray(),
        )
        assertTrue(refusal(bytes).contains("nope.thing"))
    }

    @Test
    fun refusesOtherBareboneVersion() {
        val bytes = zipOf("manifest.json" to manifest(version = 2).toByteArray(), "index.html" to "x".toByteArray())
        assertTrue(refusal(bytes).contains("manifest.json is not valid"))
    }

    @Test
    fun slugUsesTheManifestIdWhenItIsAllowed() {
        assertEquals("notes", AppBundle.slugFor(BareboneManifestParser.parse(manifest(id = "notes", name = "Whatever"))))
    }

    @Test
    fun slugFallsBackToTheNameWhenTheIdIsReserved() {
        assertEquals("my-fancy-app", AppBundle.slugFor(BareboneManifestParser.parse(manifest(id = "home", name = "My Fancy App!"))))
        assertEquals("app", AppBundle.slugFor(BareboneManifestParser.parse(manifest(id = "home-canvas", name = "!!!"))))
    }

    @Test
    fun keepBothPicksTheFirstFreeName() {
        assertEquals("notes-2", AppBundle.keepBothSlug("notes") { false })
        assertEquals("notes-3", AppBundle.keepBothSlug("notes") { it == "notes" || it == "notes-2" })
    }

    @Test
    fun keepBothStaysWithin40Chars() {
        val slug = "a".repeat(40)
        val kept = AppBundle.keepBothSlug(slug) { it == slug }
        assertEquals("a".repeat(38) + "-2", kept)
        assertEquals(40, kept.length)
    }

    @Test
    fun replaceSwapsTheFolderAndLeavesNoBackup() {
        val root = tmp.newFolder("local")
        File(root, "notes").apply { mkdirs(); File(this, "old.txt").writeText("old") }
        val staged = folderWith("staged", mapOf("manifest.json" to "{}".toByteArray(), "index.html" to "new".toByteArray()))

        AppBundle.place(staged, root, "notes", replace = true)

        assertFalse(File(root, "notes/old.txt").exists())
        assertEquals("new", File(root, "notes/index.html").readText())
        assertTrue(root.listFiles().orEmpty().none { it.name.startsWith(AppBundle.REPLACED_PREFIX) })
    }

    @Test
    fun placeWithoutReplaceRefusesAnExistingFolder() {
        val root = tmp.newFolder("local")
        File(root, "notes").mkdirs()
        val staged = folderWith("staged", mapOf("manifest.json" to "{}".toByteArray()))
        val err = runCatching { AppBundle.place(staged, root, "notes", replace = false) }.exceptionOrNull()
        assertTrue(err is IllegalStateException)
        assertTrue(File(root, "notes").isDirectory)
    }

    @Test
    fun recoversTheOldAppAfterAnInterruptedReplace() {
        // The process died after the old folder moved aside and before the new one moved in.
        val root = tmp.newFolder("local")
        File(root, "${AppBundle.REPLACED_PREFIX}notes.123").apply { mkdirs(); File(this, "old.txt").writeText("old") }
        AppBundle.recoverReplaced(root)
        assertEquals("old", File(root, "notes/old.txt").readText())
    }

    @Test
    fun recoveryDeletesTheBackupWhenTheNewAppIsInPlace() {
        // The process died after the new folder was in place: the backup is only garbage.
        val root = tmp.newFolder("local")
        File(root, "${AppBundle.REPLACED_PREFIX}notes.456").apply { mkdirs(); File(this, "old.txt").writeText("old") }
        File(root, "notes").mkdirs()
        AppBundle.recoverReplaced(root)
        assertFalse(File(root, "notes/old.txt").exists())
        assertNull(root.listFiles().orEmpty().firstOrNull { it.name.startsWith(AppBundle.REPLACED_PREFIX) })
    }
}
