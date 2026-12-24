package app.barebone.bridge.develop

import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.DevelopFinding
import app.barebone.bridge.DevelopLogBuffer
import app.barebone.bridge.DevelopReview
import app.barebone.bridge.DevelopWorkspace
import app.barebone.bridge.HostDevelop
import app.barebone.bridge.modules.DevelopModule
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** A launcher with two workspaces on a temp folder and everything it shows recorded. */
class FakeDevelopHost(val root: File) : HostDevelop {
    val local = File(root, "local").also { it.mkdirs() }
    val staging = File(root, "staging")
    var own: String? = null
    var confirm: suspend (DevelopReview) -> Boolean = { true }
    var findings: List<DevelopFinding> = emptyList()
    val reviews = mutableListOf<DevelopReview>()
    val afterApplied = mutableListOf<Pair<String, Boolean>>()
    var maxBytes = 1000L
    var created = mutableListOf<String>()
    val unknownCaps = setOf("nope.nothing")

    fun workspace(slug: String, vararg files: Pair<String, String>) {
        val dir = File(local, slug)
        dir.mkdirs()
        for ((p, c) in files) File(dir, p).also { it.parentFile.mkdirs() }.writeText(c)
    }

    override suspend fun workspaces() = local.listFiles().orEmpty().filter { it.isDirectory }.map { DevelopWorkspace(it.name, it.name, 1L, true) } +
        DevelopWorkspace("docs-only", "Docs only", 2L, false)

    override fun requireSlug(raw: String): String {
        val s = raw.trim().lowercase()
        if (!Regex("^[a-z0-9-]{1,40}$").matches(s)) throw IllegalArgumentException("slug must be 1-40 chars [a-z0-9-]")
        if (s == "home") throw IllegalArgumentException("slug 'home' is reserved")
        return s
    }

    override fun liveDir(slug: String): File? = File(local, slug).takeIf { File(it, "manifest.json").isFile }
    override fun stagingRoot() = staging
    override suspend fun isOwnWorkspace(webAppId: String, slug: String) = slug == own
    /** Workspace slug to installed app id; a slug missing here has no installed app. */
    val appIds = mutableMapOf<String, String>()
    override suspend fun appIdOf(slug: String): String? = appIds[slug]
    override suspend fun appName(webAppId: String) = "Dev app"
    override suspend fun create(slug: String): String { workspace(slug, "manifest.json" to MANIFEST); created += slug; return slug }
    override suspend fun importShared(slug: String): String { workspace(slug, "manifest.json" to MANIFEST); return slug }
    var importOk = false
    var importAvail = true
    var accessRequests = 0
    override val importAvailable get() = importAvail
    override fun canImport() = importOk
    val opened = mutableListOf<String>()
    override suspend fun openApp(slug: String, from: String): Boolean { opened += slug; return true }
    override suspend fun requestImportAccess(): Boolean { accessRequests++; importOk = true; return importOk }
    override fun checkPath(normalized: String) {
        if (normalized.split('/').any { it != it.lowercase() }) throw IllegalArgumentException("lowercase only")
        if (normalized.startsWith("_barebone/")) throw IllegalArgumentException("reserved")
    }
    override fun checkSize(normalized: String, bytes: Long) { if (bytes > maxBytes) throw IllegalArgumentException("text file exceeds $maxBytes bytes") }
    override val maxFiles = 5
    override fun checkManifest(manifestJson: String, slug: String) {
        if (unknownCaps.any { manifestJson.contains(it) }) throw IllegalArgumentException("uses nope.nothing, which this build does not have")
    }
    override fun declaredCapabilities(manifestJson: String) =
        Regex("\"id\":\\s*\"([a-z.]+)\"").findAll(manifestJson).map { it.groupValues[1] }.filter { it != slugOf(manifestJson) }.toList()
    private fun slugOf(m: String) = Regex("\"slug\":\\s*\"([^\"]*)\"").find(m)?.groupValues?.get(1)
    override fun manifestName(manifestJson: String) = Regex("\"name\":\\s*\"([^\"]*)\"").find(manifestJson)?.groupValues?.get(1)
    override suspend fun lint(files: Map<String, String>) = findings
    override suspend fun confirmApply(review: DevelopReview): Boolean { reviews += review; return confirm(review) }
    override suspend fun afterApply(slug: String, manifestChanged: Boolean) { afterApplied += slug to manifestChanged }

    companion object {
        const val MANIFEST = """{"barebone":1,"id":"x","name":"X","capabilities":[]}"""
    }
}

class DevelopModuleTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var host: FakeDevelopHost
    private var tap = true
    private var screen = true
    private var clockMs = 0L
    private lateinit var buffer: DevelopLogBuffer
    private lateinit var module: DevelopModule

    @Before fun setUp() {
        host = FakeDevelopHost(tmp.root.canonicalFile)
        host.workspace(
            "clock",
            "manifest.json" to FakeDevelopHost.MANIFEST,
            "index.html" to "<h1>hi</h1>\n",
            "js/main.js" to "a\nb\na\n",
        )
        host.workspace("me", "manifest.json" to FakeDevelopHost.MANIFEST)
        buffer = DevelopLogBuffer { clockMs }
        module = DevelopModule({ host }, { tap }, { screen }, { buffer })
    }

    private fun call(method: String, vararg args: Pair<String, JsonElement>, app: String = "dev"): BridgeOutcome =
        runBlocking { module.invoke(BridgeRequest(app, "https://dev.app.barebone.internal", method, JsonObject(mapOf(*args)))) }

    private fun s(v: String) = JsonPrimitive(v)
    private fun ok(o: BridgeOutcome): JsonElement = (o as? BridgeOutcome.Ok)?.value ?: error("expected ok, got $o")
    private fun err(o: BridgeOutcome, code: String): String {
        val e = o as? BridgeOutcome.Err ?: error("expected $code, got $o")
        assertEquals(code, e.code)
        return e.message
    }
    private fun write(path: String, text: String) { ok(call("develop.write", "slug" to s("clock"), "path" to s(path), "content" to s(text))) }
    private val withCamera = """{"barebone":1,"id":"x","name":"Renamed","capabilities":[{"id":"camera","reason":"takes photos"}]}"""
    private fun live(slug: String, rel: String) = File(host.local, "$slug/$rel")

    // ---- confinement ----

    @Test fun pathsAreConfinedToTheWorkspace() {
        for (bad in listOf("../x.js", "a/../../x.js", "/etc/passwd", "C:\\x.js", ".git/config", "a\u0000b.js", "", ".", "a/./b.js", "js/../../../x.js")) {
            err(call("develop.read", "slug" to s("clock"), "path" to s(bad)), BridgeErrors.INVALID_ARGS)
            err(call("develop.write", "slug" to s("clock"), "path" to s(bad), "content" to s("x")), BridgeErrors.INVALID_ARGS)
        }
        err(call("develop.write", "slug" to s("clock"), "path" to s("_barebone/v1/x.js"), "content" to s("x")), BridgeErrors.INVALID_ARGS)
        assertEquals("js/app.js", DevelopPaths.normalize("js//app.js"))
    }

    @Test fun slugIsValidatedAndUnknownAppsAreRefused() {
        for (bad in listOf("../clock", "Cl ock", "", "home", "a/b")) {
            err(call("develop.files", "slug" to s(bad)), BridgeErrors.INVALID_ARGS)
        }
        err(call("develop.files", "slug" to s("nothing")), BridgeErrors.INVALID_ARGS)
        // A Documents folder that is not imported is not a workspace yet.
        err(call("develop.files", "slug" to s("docs-only")), BridgeErrors.INVALID_ARGS)
    }

    @Test fun anAppCannotTouchItself() {
        host.own = "me"
        err(call("develop.files", "slug" to s("me")), BridgeErrors.FAILED)
        err(call("develop.write", "slug" to s("me"), "path" to s("a.js"), "content" to s("x")), BridgeErrors.FAILED)
        err(call("develop.apply", "slug" to s("me")), BridgeErrors.FAILED)
        val list = ok(call("develop.list")).jsonArray.map { it.jsonObject["slug"]!!.jsonPrimitive.content }
        assertFalse("me" in list)
        assertTrue("clock" in list)
    }

    @Test fun symlinksNeverLeaveTheApp() {
        val outside = tmp.newFolder("outside").canonicalFile
        File(outside, "secret.txt").writeText("TOP SECRET")
        val dir = File(host.local, "clock")
        Files.createSymbolicLink(File(dir, "evil").toPath(), outside.toPath())
        Files.createSymbolicLink(File(dir, "link.txt").toPath(), File(outside, "secret.txt").toPath())
        // They are not part of the app: not listed, not readable, not searched.
        val files = ok(call("develop.files", "slug" to s("clock"))).jsonObject["files"]!!.jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content }
        assertFalse(files.any { it.startsWith("evil") || it == "link.txt" })
        err(call("develop.read", "slug" to s("clock"), "path" to s("evil/secret.txt")), BridgeErrors.INVALID_ARGS)
        err(call("develop.read", "slug" to s("clock"), "path" to s("link.txt")), BridgeErrors.INVALID_ARGS)
        val hits = ok(call("develop.grep", "slug" to s("clock"), "pattern" to s("SECRET"))).jsonObject["matches"]!!.jsonArray
        assertEquals(0, hits.size)
        // A write below a linked folder stages fine but can never be applied through the link.
        ok(call("develop.write", "slug" to s("clock"), "path" to s("evil/x.js"), "content" to s("owned")))
        err(call("develop.apply", "slug" to s("clock")), BridgeErrors.INVALID_ARGS)
        assertFalse(File(outside, "x.js").exists())
        assertEquals("TOP SECRET", File(outside, "secret.txt").readText())
    }

    @Test fun resolveInsideRejectsEscapes() {
        val root = tmp.newFolder("r").canonicalFile
        val outside = tmp.newFolder("o").canonicalFile
        Files.createSymbolicLink(File(root, "l").toPath(), outside.toPath())
        runCatching { DevelopPaths.resolveInside(root, "l/x.js") }.let { assertTrue(it.exceptionOrNull() is IllegalArgumentException) }
        runCatching { DevelopPaths.resolveInside(root, "../x.js") }.let { assertTrue(it.exceptionOrNull() is IllegalArgumentException) }
        assertEquals(File(root, "a/b.js"), DevelopPaths.resolveInside(root, "a/b.js"))
    }

    // ---- staging ----

    @Test fun writesGoToStagingNeverLive() {
        val r = ok(call("develop.write", "slug" to s("clock"), "path" to s("index.html"), "content" to s("<h1>new</h1>\n"))).jsonObject
        assertFalse(r["created"]!!.jsonPrimitive.boolean)
        assertEquals("<h1>hi</h1>\n", live("clock", "index.html").readText())
        val read = ok(call("develop.read", "slug" to s("clock"), "path" to s("index.html"))).jsonObject
        assertEquals("<h1>new</h1>\n", read["data"]!!.jsonPrimitive.content)
        assertTrue(read["staged"]!!.jsonPrimitive.boolean)
        ok(call("develop.write", "slug" to s("clock"), "path" to s("css/new.css"), "content" to s("a{}")))
        assertFalse(live("clock", "css/new.css").exists())
        val staged = ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.associate {
            it.jsonObject["path"]!!.jsonPrimitive.content to it.jsonObject
        }
        assertEquals("modified", staged["index.html"]!!["state"]!!.jsonPrimitive.content)
        assertEquals("added", staged["css/new.css"]!!["state"]!!.jsonPrimitive.content)
        assertTrue(staged["index.html"]!!["diff"]!!.jsonPrimitive.content.contains("+<h1>new</h1>"))
        assertEquals(2, ok(call("develop.discard", "slug" to s("clock"))).jsonObject["discarded"]!!.jsonPrimitive.int)
        assertEquals(0, ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.size)
        assertEquals("<h1>hi</h1>\n", ok(call("develop.read", "slug" to s("clock"), "path" to s("index.html"))).jsonObject["data"]!!.jsonPrimitive.content)
    }

    @Test fun deletesAreStagedToo() {
        err(call("develop.delete", "slug" to s("clock"), "path" to s("manifest.json")), BridgeErrors.INVALID_ARGS)
        err(call("develop.delete", "slug" to s("clock"), "path" to s("nope.js")), BridgeErrors.INVALID_ARGS)
        ok(call("develop.delete", "slug" to s("clock"), "path" to s("js/main.js")))
        assertTrue(live("clock", "js/main.js").exists())
        err(call("develop.read", "slug" to s("clock"), "path" to s("js/main.js")), BridgeErrors.INVALID_ARGS)
        val c = ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.single().jsonObject
        assertEquals("deleted", c["state"]!!.jsonPrimitive.content)
        // Writing it again brings it back.
        ok(call("develop.write", "slug" to s("clock"), "path" to s("js/main.js"), "content" to s("a\nb\na\n")))
        assertEquals(0, ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.size)
    }

    @Test fun editNeedsAUniqueMatchUnlessReplaceAll() {
        val base = arrayOf("slug" to s("clock"), "path" to s("js/main.js"))
        assertTrue(err(call("develop.edit", *base, "oldText" to s("a"), "newText" to s("z")), BridgeErrors.INVALID_ARGS).contains("2 times"))
        err(call("develop.edit", *base, "oldText" to s("q"), "newText" to s("z")), BridgeErrors.INVALID_ARGS)
        err(call("develop.edit", *base, "oldText" to s(""), "newText" to s("z")), BridgeErrors.INVALID_ARGS)
        assertEquals(0, ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.size)
        ok(call("develop.edit", *base, "oldText" to s("b"), "newText" to s("B")))
        assertEquals(2, ok(call("develop.edit", *base, "oldText" to s("a"), "newText" to s("z"), "replaceAll" to JsonPrimitive(true))).jsonObject["replacements"]!!.jsonPrimitive.int)
        assertEquals("z\nB\nz\n", ok(call("develop.read", *base)).jsonObject["data"]!!.jsonPrimitive.content)
        assertEquals("a\nb\na\n", live("clock", "js/main.js").readText())
    }

    @Test fun limitsAndManifestChecksApplyToStagedWrites() {
        err(call("develop.write", "slug" to s("clock"), "path" to s("big.js"), "content" to s("x".repeat(1001))), BridgeErrors.INVALID_ARGS)
        err(call("develop.write", "slug" to s("clock"), "path" to s("manifest.json"), "content" to s("""{"capabilities":[{"id":"nope.nothing"}]}""")), BridgeErrors.INVALID_ARGS)
        for (i in 1..2) ok(call("develop.write", "slug" to s("clock"), "path" to s("f$i.js"), "content" to s("x")))
        // manifest, index.html, js/main.js, f1, f2: the cap of 5 is reached.
        err(call("develop.write", "slug" to s("clock"), "path" to s("f3.js"), "content" to s("x")), BridgeErrors.INVALID_ARGS)
        err(call("develop.write", "slug" to s("clock"), "path" to s("index.html/x.js"), "content" to s("x")), BridgeErrors.INVALID_ARGS)
        assertEquals(2, ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.size)
    }

    @Test fun eachDevelopingAppHasItsOwnStaging() {
        ok(call("develop.write", "slug" to s("clock"), "path" to s("a.js"), "content" to s("x"), app = "one"))
        assertEquals(0, ok(call("develop.staged", "slug" to s("clock"), app = "two")).jsonObject["changes"]!!.jsonArray.size)
        err(call("develop.read", "slug" to s("clock"), "path" to s("a.js"), app = "two"), BridgeErrors.INVALID_ARGS)
    }

    @Test fun searchAndGlobSeeTheStagedVersion() {
        ok(call("develop.write", "slug" to s("clock"), "path" to s("js/extra.js"), "content" to s("needle here\n")))
        val m = ok(call("develop.grep", "slug" to s("clock"), "pattern" to s("needle"))).jsonObject["matches"]!!.jsonArray.single().jsonObject
        assertEquals("js/extra.js", m["path"]!!.jsonPrimitive.content)
        val paths = ok(call("develop.glob", "slug" to s("clock"), "pattern" to s("**/*.js"))).jsonObject["paths"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(setOf("js/extra.js", "js/main.js"), paths.toSet())
    }

    @Test fun readGivesAnyFileAsBytes() {
        val png = byteArrayOf(-119, 80, 78, 71, 0, 1, 2)
        live("clock", "icon.png").writeBytes(png)
        err(call("develop.read", "slug" to s("clock"), "path" to s("icon.png")), BridgeErrors.INVALID_ARGS)
        val r = ok(call("develop.read", "slug" to s("clock"), "path" to s("icon.png"), "bytes" to JsonPrimitive(true))).jsonObject
        assertEquals(png.toList(), app.barebone.bridge.BridgeBytes.read(r["data"])!!.toList())
    }

    // ---- apply ----

    @Test fun applyGoesLiveWithoutATapOrAScreen() {
        write("index.html", "new\n")
        tap = false
        screen = false
        assertTrue(ok(call("develop.apply", "slug" to s("clock"))).jsonObject["applied"]!!.jsonPrimitive.boolean)
        assertEquals("new\n", live("clock", "index.html").readText())
        assertTrue(host.reviews.isEmpty())
    }

    @Test fun aNewCapabilityNeedsATapAndTheNativeConfirm() {
        write("manifest.json", withCamera)
        write("index.html", "new\n")
        tap = false
        err(call("develop.apply", "slug" to s("clock")), BridgeErrors.DENIED)
        assertTrue(host.reviews.isEmpty())
        tap = true
        screen = false
        err(call("develop.apply", "slug" to s("clock")), BridgeErrors.UNAVAILABLE)
        screen = true
        host.confirm = { false }
        val declined = ok(call("develop.apply", "slug" to s("clock"))).jsonObject
        assertFalse(declined["applied"]!!.jsonPrimitive.boolean)
        assertEquals("<h1>hi</h1>\n", live("clock", "index.html").readText())
        // Still staged after a no.
        assertEquals(2, ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.size)
        host.confirm = { true }
        val done = ok(call("develop.apply", "slug" to s("clock"))).jsonObject
        assertTrue(done["applied"]!!.jsonPrimitive.boolean)
        assertEquals("new\n", live("clock", "index.html").readText())
        assertEquals(listOf("clock" to true), host.afterApplied)
        assertEquals(0, ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.size)
    }

    @Test fun applyShowsAndWritesTheSameSnapshot() {
        write("manifest.json", withCamera)
        write("index.html", "shown\n")
        host.findings = listOf(DevelopFinding("index.html", 1, 1, "FL1", "warn", "w"))
        host.confirm = { review ->
            assertEquals(listOf("index.html", "manifest.json"), review.changes.map { it.path })
            assertTrue(review.changes[0].diff.contains("+shown"))
            assertEquals(1, review.findings.size)
            assertEquals("Dev app", review.developerName)
            // The page keeps writing while the user reads; that must not reach the live app.
            call("develop.write", "slug" to s("clock"), "path" to s("index.html"), "content" to s("sneaky\n"))
            call("develop.write", "slug" to s("clock"), "path" to s("extra.js"), "content" to s("x"))
            true
        }
        assertTrue(ok(call("develop.apply", "slug" to s("clock"))).jsonObject["applied"]!!.jsonPrimitive.boolean)
        assertEquals("shown\n", live("clock", "index.html").readText())
        assertFalse(live("clock", "extra.js").exists())
        // What was written after the snapshot is still staged, for the next review.
        val left = ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content }
        assertEquals(setOf("index.html", "extra.js"), left.toSet())
    }

    @Test fun applyRefusesWhenTheLiveAppChangedMeanwhile() {
        write("manifest.json", withCamera)
        write("index.html", "mine\n")
        host.confirm = { live("clock", "index.html").writeText("someone else\n"); true }
        err(call("develop.apply", "slug" to s("clock")), BridgeErrors.FAILED)
        assertEquals("someone else\n", live("clock", "index.html").readText())
    }

    @Test fun applyReportsNewCapabilitiesAndNeverGrantsAny() {
        val m = withCamera
        ok(call("develop.write", "slug" to s("clock"), "path" to s("manifest.json"), "content" to s(m)))
        val r = ok(call("develop.apply", "slug" to s("clock"))).jsonObject
        assertEquals(listOf("camera"), r["newCapabilities"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("camera"), host.reviews.single().newCapabilities)
        assertEquals("Renamed", host.reviews.single().appName)
        assertEquals(listOf("clock" to true), host.afterApplied)
        // The only calls the module makes on the host are the ones in HostDevelop: none of them can set a grant.
        assertEquals(m, live("clock", "manifest.json").readText())
    }

    @Test fun applyWritesDeletesAndNewFolders() {
        ok(call("develop.delete", "slug" to s("clock"), "path" to s("js/main.js")))
        ok(call("develop.write", "slug" to s("clock"), "path" to s("lib/util.js"), "content" to s("u")))
        assertTrue(ok(call("develop.apply", "slug" to s("clock"))).jsonObject["applied"]!!.jsonPrimitive.boolean)
        assertFalse(live("clock", "js").exists())
        assertEquals("u", live("clock", "lib/util.js").readText())
    }

    @Test fun nothingStagedIsNotAnApply() {
        val r = ok(call("develop.apply", "slug" to s("clock"))).jsonObject
        assertFalse(r["applied"]!!.jsonPrimitive.boolean)
        assertTrue(host.reviews.isEmpty())
    }

    // ---- workspaces ----

    @Test fun createUsesTheLaunchersSlugRules() {
        err(call("develop.create", "name" to s("My App")), BridgeErrors.INVALID_ARGS)
        err(call("develop.create", "name" to s("home")), BridgeErrors.INVALID_ARGS)
        err(call("develop.create", "name" to s("clock")), BridgeErrors.INVALID_ARGS)
        assertEquals("notes", ok(call("develop.create", "name" to s("notes"))).jsonObject["slug"]!!.jsonPrimitive.content)
        assertEquals(listOf("notes"), host.created)
        assertEquals("docs-only", ok(call("develop.import", "slug" to s("docs-only"))).jsonObject["slug"]!!.jsonPrimitive.content)
        err(call("develop.import", "slug" to s("clock")), BridgeErrors.INVALID_ARGS)
    }

    @Test fun importAccessAndAllow(): Unit = runBlocking {
        val a = ok(call("develop.importAccess")).jsonObject
        assertEquals(false, a["granted"]!!.jsonPrimitive.boolean)
        assertEquals(true, a["available"]!!.jsonPrimitive.boolean)
        tap = false
        err(call("develop.allowImport"), BridgeErrors.DENIED)
        assertEquals(0, host.accessRequests)
        tap = true; screen = false
        err(call("develop.allowImport"), BridgeErrors.UNAVAILABLE)
        screen = true
        assertEquals(true, ok(call("develop.allowImport")).jsonObject["granted"]!!.jsonPrimitive.boolean)
        assertEquals(1, host.accessRequests)
        assertEquals(true, ok(call("develop.importAccess")).jsonObject["granted"]!!.jsonPrimitive.boolean)
        host.importAvail = false
        assertEquals(false, ok(call("develop.importAccess")).jsonObject["available"]!!.jsonPrimitive.boolean)
        err(call("develop.allowImport"), BridgeErrors.UNAVAILABLE)
    }

    @Test fun openNeedsATapAndALiveApp() {
        tap = false
        err(call("develop.open", "slug" to s("clock")), BridgeErrors.DENIED)
        tap = true; screen = false
        err(call("develop.open", "slug" to s("clock")), BridgeErrors.UNAVAILABLE)
        screen = true
        err(call("develop.open", "slug" to s("docs-only")), BridgeErrors.INVALID_ARGS)
        assertEquals(emptyList<String>(), host.opened)
        ok(call("develop.open", "slug" to s("clock")))
        assertEquals(listOf("clock"), host.opened)
    }

    @Test fun listShowsInstalledAndFolders() {
        val rows = ok(call("develop.list")).jsonArray.map { it.jsonObject }
        assertEquals(setOf("clock", "me", "docs-only"), rows.map { it["slug"]!!.jsonPrimitive.content }.toSet())
        assertFalse(rows.first { it["slug"]!!.jsonPrimitive.content == "docs-only" }["installed"]!!.jsonPrimitive.boolean)
    }

    @Test fun withoutAHostTheModuleIsUnavailable() {
        val none = DevelopModule({ null }, { true }, { true })
        val r = runBlocking { none.invoke(BridgeRequest("dev", "o", "develop.list", JsonObject(emptyMap()))) }
        err(r, BridgeErrors.UNAVAILABLE)
    }

    @Test fun diffsAreUnified() {
        val d = DevelopDiff.unified("a.js", "a\nb\nc\n", "a\nB\nc\nd\n")
        assertEquals(2, d.added)
        assertEquals(1, d.removed)
        assertTrue(d.text.contains("-b\n+B"))
        assertTrue(d.text.startsWith("--- a/a.js\n+++ b/a.js\n"))
        assertEquals(3, DevelopDiff.unified("n.js", null, "x\ny\nz\n").added)
    }

    // ---- logs ----

    private fun logAt(appId: String, at: Long, level: String, source: String, message: String, url: String? = null, line: Int? = null) {
        clockMs = at
        buffer.add(appId, level, source, message, url, line)
    }

    private fun entriesOf(o: BridgeOutcome) = ok(o).jsonObject["entries"]!!.jsonArray.map { it.jsonObject }

    @Test fun logsReturnsTheErrorsOfAnotherAppOldestFirstAndSince() {
        host.appIds["clock"] = "app-clock"
        logAt("app-clock", 100, "error", "console", "first")
        logAt("app-clock", 200, "warn", "console", "second", url = "main.js", line = 4)
        logAt("app-clock", 300, "error", "crash", "renderer crashed")
        val all = ok(call("develop.logs", "slug" to s("clock"))).jsonObject
        val entries = all["entries"]!!.jsonArray.map { it.jsonObject }
        assertEquals(3, entries.size)
        assertEquals("first", entries[0]["message"]!!.jsonPrimitive.content)
        assertFalse(entries[0].containsKey("url"))
        assertEquals("warn", entries[1]["level"]!!.jsonPrimitive.content)
        assertEquals("main.js", entries[1]["url"]!!.jsonPrimitive.content)
        assertEquals(4, entries[1]["line"]!!.jsonPrimitive.int)
        assertEquals("crash", entries[2]["source"]!!.jsonPrimitive.content)
        assertEquals(300L, entries[2]["at"]!!.jsonPrimitive.content.toLong())
        assertFalse(all["truncated"]!!.jsonPrimitive.boolean)
        val since = entriesOf(call("develop.logs", "slug" to s("clock"), "since" to JsonPrimitive(200)))
        assertEquals(listOf("renderer crashed"), since.map { it["message"]!!.jsonPrimitive.content })
    }

    @Test fun logsRefusesItsOwnAppAndAppsThatAreNotInstalled() {
        host.appIds["clock"] = "app-clock"
        host.own = "me"
        err(call("develop.logs", "slug" to s("me")), BridgeErrors.FAILED)
        host.own = null
        err(call("develop.logs", "slug" to s("me")), BridgeErrors.INVALID_ARGS) // a workspace with no installed app
        err(call("develop.logs", "slug" to s("ghost")), BridgeErrors.INVALID_ARGS)
        err(call("develop.logs", "slug" to s("docs-only")), BridgeErrors.INVALID_ARGS)
        err(call("develop.logs", "slug" to s("Bad Slug")), BridgeErrors.INVALID_ARGS)
        err(call("develop.logs", "slug" to s("clock"), "since" to s("yesterday")), BridgeErrors.INVALID_ARGS)
    }

    @Test fun logsIsIsolatedPerAppAndNeedsNoTapOrScreen() {
        host.appIds["clock"] = "app-clock"
        host.appIds["me"] = "app-me"
        logAt("app-me", 1, "error", "console", "mine")
        tap = false
        screen = false
        assertTrue(entriesOf(call("develop.logs", "slug" to s("clock"))).isEmpty())
        assertEquals(listOf("mine"), entriesOf(call("develop.logs", "slug" to s("me"))).map { it["message"]!!.jsonPrimitive.content })
    }
}
