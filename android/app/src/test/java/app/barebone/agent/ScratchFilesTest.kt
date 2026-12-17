package app.barebone.agent

import app.barebone.config.AgentConfig
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScratchFilesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun fetchNamesAreStableAndSafe() {
        assertEquals(
            "raw.githubusercontent.com/permissionlesstech/bitchat/main/bitchat/Services/BLEService.swift",
            ScratchFiles.fetchName("https://raw.githubusercontent.com/permissionlesstech/bitchat/main/bitchat/Services/BLEService.swift"),
        )
        assertEquals("example.com/index.txt", ScratchFiles.fetchName("https://example.com/"))
        val q1 = ScratchFiles.fetchName("https://api.x.test/repos?page=1")
        val q2 = ScratchFiles.fetchName("https://api.x.test/repos?page=2")
        assertTrue(q1 != q2)
        assertEquals(q1, ScratchFiles.fetchName("https://api.x.test/repos?page=1"))
        assertFalse(ScratchFiles.fetchName("https://x.test/a/../../etc/passwd").contains(".."))
    }

    @Test
    fun savedPagesAreReadGreppedAndRemembered() {
        val s = ScratchFiles(tmp.root)
        val url = "https://x.test/src/Packets.swift"
        val path = s.saveFetch(url, "import Foundation\nstruct Packet {\n  func encode() -> Data\n}\n")
        assertEquals("scratch/fetch/x.test/src/Packets.swift", path)
        assertEquals(path, s.pathOf(url))
        assertTrue(s.read(path).contains("struct Packet"))
        val hit = s.grep("func encode", "scratch/fetch/**", 0)
        assertEquals("scratch/fetch/x.test/src/Packets.swift:3:  func encode() -> Data", hit)
        assertTrue(s.glob("scratch/**").contains(path))
        assertNull(ScratchFiles(tmp.root).pathOf(url))
    }

    @Test
    fun scratchIsConfinedToItsFolders() {
        val s = ScratchFiles(tmp.root)
        tmp.newFile("state.json").writeText("{}")
        assertTrue(runCatching { s.read("scratch/../state.json") }.isFailure)
        assertTrue(runCatching { s.read("scratch/state.json") }.isFailure)
        assertTrue(runCatching { s.read("scratch/fetch/../../state.json") }.isFailure)
        assertTrue(ScratchFiles.isScratch("scratch/fetch/a.txt"))
        assertFalse(ScratchFiles.isScratch("main.js"))
    }

    @Test
    fun receiptShowsAnOutlineInsteadOfTheFile() {
        val code = (1..300).joinToString("\n") { i -> if (i % 50 == 0) "    func step$i() {" else "    let x$i = $i" }
        val r = ScratchFiles.receipt("scratch/fetch/x.test/a.swift", code)
        assertTrue(r.contains("Outline:"))
        assertTrue(r.contains("50: func step50() {"))
        assertFalse(r.contains("let x7 "))
        assertTrue(r.contains("files.grep"))
        assertTrue(r.length < 2_000)
    }

    @Test
    fun longReportsKeepVerdictAndFindings() {
        val s = ScratchFiles(tmp.root)
        val report = buildString {
            append("apps.verify demo: FAIL, 2 errors\nready: complete\n---\n")
            repeat(400) { append("console log line $it\n") }
            append("ERROR main.js:12 TypeError: x is undefined\n")
            append("WARN slow paint\n")
        }
        val path = s.saveReport("apps.verify", report)
        assertEquals("scratch/verify/apps.verify-1.txt", path)
        val c = ScratchFiles.condense(path, report)
        assertTrue(c.startsWith("apps.verify demo: FAIL"))
        assertTrue(c.contains("TypeError: x is undefined"))
        assertTrue(c.contains("WARN slow paint"))
        assertFalse(c.contains("console log line 200"))
        assertTrue(c.contains(path))
        assertEquals("scratch/verify/apps.verify-2.txt", s.saveReport("apps.verify", "ok"))
    }

    private fun tool(id: String, size: Int) = listOf(
        ChatMessage(role = "assistant", tool_calls = listOf(ToolCall(id = id, function = ToolCallFn("web.fetch", "{}")))),
        ChatMessage(role = "tool", tool_call_id = id, name = "web.fetch", content = "x".repeat(size) + " scratch/fetch/h/$id.txt"),
    )

    @Test
    fun budgetPruneReachesInsideOneLongTurn() {
        // One user message, then 12 results of ~5k tokens: the user-turn rule alone clears nothing.
        val history = mutableListOf(ChatMessage(role = "user", content = "keep working"))
        repeat(12) { history += tool("c$it", 20_000) }
        assertEquals(0, AgentContext.pruneToolBodies(history.toMutableList()))
        val cleared = AgentContext.pruneToolBodies(history, keepTokens = 16_000)
        assertTrue(cleared >= AgentContext.PRUNE_MIN_TOKENS)
        val bodies = history.filter { it.role == "tool" }.map { it.content!! }
        assertTrue(bodies.last().length > 10_000)
        assertTrue(bodies.first().startsWith("[cleared] web.fetch"))
        assertTrue(bodies.first().contains("saved at scratch/fetch/h/c0.txt"))
    }

    @Test
    fun budgetPruneWaitsUntilEnoughCanGo() {
        val history = mutableListOf(ChatMessage(role = "user", content = "go"))
        repeat(3) { history += tool("c$it", 20_000) }
        // ~15k tokens of output, keep 12k: only ~5k could go, below the batch minimum.
        assertEquals(0, AgentContext.pruneToolBodies(history, keepTokens = 12_000))
    }

    @Test
    fun compactsAtEightyPercent() {
        val cfg = app.barebone.config.parseAgent(emptyMap()).copy(contextWindow = 100_000, maxTokens = 4_000)
        val msgs = listOf(ChatMessage(role = "user", content = "hi"))
        assertFalse(AgentContext.shouldCompact(msgs, emptyList(), cfg, lastPromptTokens = 70_000))
        assertTrue(AgentContext.shouldCompact(msgs, emptyList(), cfg, lastPromptTokens = 81_000))
    }

    @Test
    fun previewRecordingsAreNumberedAndGreppable() {
        val s = ScratchFiles(tmp.root)
        assertNull(s.latestPreview())
        assertEquals("scratch/preview/run-1.txt", s.savePreview("+0.100s EVENT a.b {}\n"))
        val second = s.savePreview("+0.200s EVENT ble.characteristic {\"base64\":\"AQ==\"}\n")
        assertEquals("scratch/preview/run-2.txt", second)
        File(tmp.root, "preview/run-2.txt").setLastModified(System.currentTimeMillis() + 5_000)
        assertEquals(second, s.latestPreview())
        assertTrue(s.grep("ble.characteristic", "scratch/preview/**", 0).contains("scratch/preview/run-2.txt:1:"))
        assertTrue(s.list("scratch/").contains("preview/"))
    }
}
