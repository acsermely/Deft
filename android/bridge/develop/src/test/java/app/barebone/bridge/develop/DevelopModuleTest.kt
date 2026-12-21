package app.barebone.bridge.develop

import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.DevelopFinding
import app.barebone.bridge.DevelopReview
import app.barebone.bridge.DevelopWorkspace
import app.barebone.bridge.HostDevelop
import app.barebone.bridge.modules.DevelopModule
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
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
    var previewOk = true
    val reviews = mutableListOf<DevelopReview>()
    val beforeApplied = mutableListOf<List<String>>()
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
    override suspend fun appName(webAppId: String) = "Dev app"
    override suspend fun create(slug: String): String { workspace(slug, "manifest.json" to MANIFEST); created += slug; return slug }
    override suspend fun importShared(slug: String): String { workspace(slug, "manifest.json" to MANIFEST); return slug }
    var importOk = false
    var importAvail = true
    var accessRequests = 0
    override val importAvailable get() = importAvail
    override fun canImport() = importOk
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
    override suspend fun preview(webAppId: String, slug: String, dir: File) = previewOk && File(dir, "manifest.json").isFile
    var verifiedFiles: List<String> = emptyList()
    var debug = mutableListOf<app.barebone.bridge.DevelopDebugEntry>()
    override suspend fun verify(slug: String, dir: File): app.barebone.bridge.DevelopCheck {
        // The module hands over a private copy of the staged version.
        verifiedFiles = dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).path }.sorted().toList()
        return app.barebone.bridge.DevelopCheck(
            ok = false,
            findings = listOf(app.barebone.bridge.DevelopCheckFinding("error", "console", "boom", "app.js", 3)),
            title = "T", text = "hello", elements = 7, bridge = true,
            tests = listOf(app.barebone.bridge.DevelopTestCase("a", true), app.barebone.bridge.DevelopTestCase("b", false, "nope")),
        )
    }
    override fun debugEntries(slug: String) = debug.toList()
    override fun clearDebug(slug: String) { debug.clear() }
    override suspend fun confirmApply(review: DevelopReview): Boolean { reviews += review; return confirm(review) }
    override fun beforeApply(slug: String, paths: List<String>) { beforeApplied += paths }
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
        module = DevelopModule({ host }, { tap }, { screen })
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

    @Test fun verifyReportsTheStagedVersionAndLeavesNoCopyBehind() {
        ok(call("develop.write", "slug" to s("clock"), "path" to s("new.js"), "content" to s("x")))
        val r = ok(call("develop.verify", "slug" to s("clock"))).jsonObject
        assertEquals(false, r["ok"]!!.jsonPrimitive.content.toBoolean())
        assertTrue("new.js" in host.verifiedFiles)
        val f = r["findings"]!!.jsonArray[0].jsonObject
        assertEquals("error", f["level"]!!.jsonPrimitive.content)
        assertEquals("console", f["source"]!!.jsonPrimitive.content)
        assertEquals("3", f["line"]!!.jsonPrimitive.content)
        assertEquals("hello", r["rendered"]!!.jsonObject["text"]!!.jsonPrimitive.content)
        val t = r["tests"]!!.jsonObject
        assertEquals("1", t["passed"]!!.jsonPrimitive.content)
        assertEquals("1", t["failed"]!!.jsonPrimitive.content)
        assertEquals("nope", t["results"]!!.jsonArray[1].jsonObject["message"]!!.jsonPrimitive.content)
        assertEquals(0, File(host.staging, "").walkTopDown().count { it.isDirectory && it.name.endsWith(".verify") })
        err(call("develop.verify", "slug" to s("nothing")), BridgeErrors.INVALID_ARGS)
    }

    @Test fun debugReadsAndClearsTheRing() {
        host.debug += app.barebone.bridge.DevelopDebugEntry("warn", "console", "careful", "a.js", null, 5L)
        val first = ok(call("develop.debug", "slug" to s("clock"))).jsonObject["entries"]!!.jsonArray
        assertEquals(1, first.size)
        assertEquals("5", first[0].jsonObject["at"]!!.jsonPrimitive.content)
        assertFalse(first[0].jsonObject.containsKey("line"))
        ok(call("develop.debug", "slug" to s("clock"), "clear" to JsonPrimitive(true)))
        assertEquals(0, ok(call("develop.debug", "slug" to s("clock"))).jsonObject["entries"]!!.jsonArray.size)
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

    @Test fun lintRunsOnTheStagedFiles() {
        host.findings = listOf(DevelopFinding("index.html", 1, 1, "FL1", "error", "bad"), DevelopFinding("a.js", 2, 1, "FL2", "warn", "meh"))
        val r = ok(call("develop.lint", "slug" to s("clock"))).jsonObject
        assertEquals(1, r["errors"]!!.jsonPrimitive.int)
        assertEquals(1, r["warnings"]!!.jsonPrimitive.int)
    }

    // ---- preview and apply ----

    @Test fun previewNeedsTheAppOnScreenAndShowsAPrivateCopy() {
        screen = false
        err(call("develop.preview", "slug" to s("clock")), BridgeErrors.UNAVAILABLE)
        screen = true
        ok(call("develop.write", "slug" to s("clock"), "path" to s("index.html"), "content" to s("staged\n")))
        assertTrue(ok(call("develop.preview", "slug" to s("clock"))).jsonObject["shown"]!!.jsonPrimitive.boolean)
        host.previewOk = false
        err(call("develop.preview", "slug" to s("clock")), BridgeErrors.FAILED)
        assertEquals("<h1>hi</h1>\n", live("clock", "index.html").readText())
    }

    @Test fun applyNeedsATapAndTheNativeConfirm() {
        ok(call("develop.write", "slug" to s("clock"), "path" to s("index.html"), "content" to s("new\n")))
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
        assertTrue(host.beforeApplied.isEmpty())
        // Still staged after a no.
        assertEquals(1, ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.size)
        host.confirm = { true }
        val done = ok(call("develop.apply", "slug" to s("clock"))).jsonObject
        assertTrue(done["applied"]!!.jsonPrimitive.boolean)
        assertEquals("new\n", live("clock", "index.html").readText())
        assertEquals(listOf(listOf("index.html")), host.beforeApplied)
        assertEquals(listOf("clock" to false), host.afterApplied)
        assertEquals(0, ok(call("develop.staged", "slug" to s("clock"))).jsonObject["changes"]!!.jsonArray.size)
    }

    @Test fun applyShowsAndWritesTheSameSnapshot() {
        ok(call("develop.write", "slug" to s("clock"), "path" to s("index.html"), "content" to s("shown\n")))
        host.findings = listOf(DevelopFinding("index.html", 1, 1, "FL1", "warn", "w"))
        host.confirm = { review ->
            assertEquals(listOf("index.html"), review.changes.map { it.path })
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
        ok(call("develop.write", "slug" to s("clock"), "path" to s("index.html"), "content" to s("mine\n")))
        host.confirm = { live("clock", "index.html").writeText("someone else\n"); true }
        err(call("develop.apply", "slug" to s("clock")), BridgeErrors.FAILED)
        assertEquals("someone else\n", live("clock", "index.html").readText())
    }

    @Test fun applyReportsNewCapabilitiesAndNeverGrantsAny() {
        val m = """{"barebone":1,"id":"x","name":"Renamed","capabilities":[{"id":"camera","reason":"takes photos"}]}"""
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

}
