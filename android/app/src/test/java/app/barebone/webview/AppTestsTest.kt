package app.barebone.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppTestsTest {
    @Test
    fun discoverKeepsOnlyTestModules() {
        val found = AppTests.discover(listOf("main.js", "tests/b.test.js", "a.test.js", "_barebone/x.test.js", "../up.test.js", "notes.test.md"))
        assertEquals(listOf("a.test.js", "tests/b.test.js"), found)
    }

    @Test
    fun validRefusesEscapesAndSchemes() {
        assertTrue(AppTests.valid("lib/packet.test.js"))
        assertFalse(AppTests.valid("/abs.test.js"))
        assertFalse(AppTests.valid("a/../../b.js"))
        assertFalse(AppTests.valid("https://x.test/a.js"))
        assertFalse(AppTests.valid("a.css"))
        assertFalse(AppTests.valid("x'.js"))
    }

    @Test
    fun runJsQuotesFilesAndFilter() {
        val js = AppTests.runJs(listOf("a.test.js"), "he said \"hi\"")
        assertTrue(js.contains("[\"a.test.js\"]"))
        assertTrue(js.contains("\"he said \\\"hi\\\"\""))
        assertTrue(AppTests.runJs(listOf("a.test.js"), "").contains(",null)"))
    }

    @Test
    fun reportListsFailuresWithTheLineThenPasses() {
        val raw = """{"done":true,"files":[{"file":"p.test.js","count":2}],"results":[
            {"name":"header","file":"p.test.js","ok":false,"ms":1,"error":"bytes differ at offset 12","at":"at encode (lib/packet.js:88:5)"},
            {"name":"decode","file":"p.test.js","ok":true,"ms":0}]}"""
        assertTrue(AppTests.done(raw))
        val out = AppTests.report("chat", listOf("p.test.js"), raw, null, emptyList())
        assertTrue(out.startsWith("apps.test chat: FAIL, 1 passed, 1 failed (1 file)"))
        assertTrue(out.contains("UNTRUSTED CONTENT"))
        assertTrue(out.contains("FAIL p.test.js › header: bytes differ at offset 12 (at encode (lib/packet.js:88:5))"))
        assertTrue(out.contains("PASS: decode"))
    }

    @Test
    fun reportPassesOnlyWhenEverythingRan() {
        val raw = """{"done":true,"files":[{"file":"a.test.js","count":1}],"results":[{"name":"x","file":"a.test.js","ok":true,"ms":0}]}"""
        assertTrue(AppTests.report("s", listOf("a.test.js"), raw, null, emptyList()).startsWith("apps.test s: PASS, 1 passed"))
        val lost = AppTests.report("s", listOf("a.test.js"), raw, "test runner did not start", emptyList())
        assertTrue(lost.contains("FAIL"))
        assertTrue(lost.contains("ERROR run did not finish: test runner did not start"))
    }

    @Test
    fun reportNamesFilesThatDidNotLoadAndEmptyFiles() {
        val broken = """{"done":true,"files":[{"file":"a.test.js","error":"Unexpected token"}],"results":[]}"""
        assertTrue(AppTests.report("s", listOf("a.test.js"), broken, null, emptyList()).contains("ERROR a.test.js did not load: Unexpected token"))
        val empty = """{"done":true,"files":[{"file":"a.test.js","count":0}],"results":[]}"""
        assertTrue(AppTests.report("s", listOf("a.test.js"), empty, null, emptyList()).contains("no tests registered"))
    }

    @Test
    fun reportCapsPageText() {
        val long = "x".repeat(5000)
        val raw = """{"done":true,"files":[],"results":[{"name":"$long","file":"a","ok":false,"error":"$long"}]}"""
        val out = AppTests.report("s", listOf("a"), raw, null, List(12) { "boom" })
        assertTrue(out.length < 2_000)
        assertTrue(out.contains("4 more console errors"))
    }

    @Test
    fun garbageStateIsNotDone() {
        assertFalse(AppTests.done(""))
        assertFalse(AppTests.done("not json"))
        assertFalse(AppTests.done("""{"done":false}"""))
    }
}
