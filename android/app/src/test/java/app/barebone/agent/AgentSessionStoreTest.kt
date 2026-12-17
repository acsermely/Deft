package app.barebone.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentSessionStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun nextNumberIsLargestPlusOne() {
        assertEquals(1, SessionRules.nextNumber(emptyList()))
        assertEquals(6, SessionRules.nextNumber(listOf(4, 5)))
        assertEquals(5, SessionRules.nextNumber(listOf(4)))
        assertEquals(4, SessionRules.nextNumber(listOf(1, 3)))
    }

    @Test
    fun nameComesFromTheFirstPrompt() {
        assertEquals("Add a dark mode", SessionRules.nameFrom("  Add a dark mode  ", 2))
        assertEquals("Rebuild the bitchat mesh chat with…", SessionRules.nameFrom("Rebuild the bitchat mesh chat with BLE and Noise", 1))
        assertEquals("Session 3", SessionRules.nameFrom("   \n  ", 3))
        assertEquals("fix it", SessionRules.nameFrom("\n\nfix it.\nmore detail here", 1))
        val long = SessionRules.nameFrom("Supercalifragilisticexpialidocious-and-then-some-more-words", 1)
        assertTrue(long.endsWith("…"))
        assertTrue(long.length <= 41)
    }

    @Test
    fun savesAndReadsSessions() {
        val store = AgentSessionStore(tmp.root)
        val meta = SessionMeta("abc-1", "notes", 2, "Add a clock", 10, 20)
        store.saveMeta(meta)
        val call = ToolCall("c1", function = ToolCallFn("files.delete", "{\"path\":\"a.js\"}"))
        val state = SavedState(
            lines = listOf(SavedLine("1", "user", "Add a clock"), SavedLine("2", "assistant", "Done")),
            history = listOf(ChatMessage(role = "user", content = "Add a clock"), ChatMessage(role = "assistant", tool_calls = listOf(call))),
            pending = listOf(AgentSessionStore.toSaved(PendingTool(call, ToolKind.WRITE, "delete a.js"))),
            error = SavedError("http", "boom", 500),
        )
        store.saveState("abc-1", state)
        assertEquals(listOf(meta), store.listMeta())
        val back = store.loadState("abc-1")
        assertEquals(state, back)
        assertEquals(ToolKind.WRITE, AgentSessionStore.fromSaved(back.pending.single())!!.kind)

        store.saveIndex(SavedIndex(listOf("home", "notes"), "notes", mapOf("notes" to "abc-1")))
        assertEquals("abc-1", store.loadIndex().current["notes"])

        store.delete("abc-1")
        assertTrue(store.listMeta().isEmpty())
        assertEquals(SavedState(), store.loadState("abc-1"))
    }

    @Test
    fun logOnlyFoldersAreNotSessions() {
        java.io.File(tmp.root, "sessions/old-log").apply { mkdirs() }.resolve("events.jsonl").writeText("{}\n")
        assertTrue(AgentSessionStore(tmp.root).listMeta().isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPathLikeIds() {
        AgentSessionStore(tmp.root).delete("../config")
    }
}
