package app.barebone.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevelopLogsTest {
    private var now = 0L
    private fun buf(perApp: Int = DevelopLogBuffer.PER_APP, maxApps: Int = DevelopLogBuffer.MAX_APPS) =
        DevelopLogBuffer(perApp, maxApps) { now }

    private fun DevelopLogBuffer.err(app: String, message: String, at: Long = now) {
        now = at
        add(app, "error", "console", message, null, null)
    }

    @Test fun keepsTheLastEntriesOfAnAppOldestFirst() {
        val b = buf()
        for (i in 1..250) b.err("a", "m$i", at = i.toLong())
        val r = b.read("a", null)
        assertEquals(200, r.entries.size)
        assertEquals("m51", r.entries.first().message)
        assertEquals("m250", r.entries.last().message)
        assertTrue(r.truncated)
    }

    @Test fun truncatedOnlyWhenADroppedEntryIsNewerThanSince() {
        val b = buf(perApp = 2)
        b.err("a", "x1", at = 1)
        b.err("a", "x2", at = 2)
        b.err("a", "x3", at = 3) // drops x1, which was at 1
        assertTrue(b.read("a", null).truncated)
        assertTrue(b.read("a", 0).truncated)
        assertFalse(b.read("a", 1).truncated)
    }

    @Test fun messagesAreCutTo600Characters() {
        val b = buf()
        b.err("a", "x".repeat(1000))
        assertEquals(600, b.read("a", null).entries.single().message.length)
    }

    @Test fun aRepeatedLineRightAfterItselfIsOneEntryWithACount() {
        val b = buf()
        b.err("a", "boom", at = 1)
        b.err("a", "boom", at = 2)
        b.err("a", "boom", at = 3)
        b.err("a", "other", at = 4)
        b.err("a", "boom", at = 5)
        val r = b.read("a", null).entries
        assertEquals(3, r.size)
        assertEquals("boom (×3)", r[0].message)
        assertEquals(3L, r[0].at)
        assertEquals("other", r[1].message)
        assertEquals("boom", r[2].message)
    }

    @Test fun aDifferentLevelSourceOrUrlIsNotCollapsed() {
        val b = buf()
        b.add("a", "error", "console", "same", null, null)
        b.add("a", "warn", "console", "same", null, null)
        b.add("a", "error", "bridge", "same", null, null)
        b.add("a", "error", "console", "same", "main.js", 2)
        assertEquals(4, b.read("a", null).entries.size)
    }

    @Test fun sinceKeepsOnlyLaterEntries() {
        val b = buf()
        b.err("a", "a", at = 10)
        b.err("a", "b", at = 20)
        b.err("a", "c", at = 30)
        assertEquals(listOf("c"), b.read("a", 20).entries.map { it.message })
        assertEquals(3, b.read("a", 0).entries.size)
    }

    @Test fun appsAreIsolated() {
        val b = buf()
        b.err("a", "for a", at = 1)
        b.err("b", "for b", at = 2)
        assertEquals(listOf("for a"), b.read("a", null).entries.map { it.message })
        assertEquals(listOf("for b"), b.read("b", null).entries.map { it.message })
        assertTrue(b.read("nobody", null).entries.isEmpty())
    }

    @Test fun clearForgetsOneAppAndItsDroppedMark() {
        val b = buf(perApp = 1)
        b.err("a", "x1", at = 1)
        b.err("a", "x2", at = 2) // drops x1
        b.err("b", "kept", at = 3)
        b.clear("a")
        val gone = b.read("a", null)
        assertTrue(gone.entries.isEmpty())
        assertFalse(gone.truncated)
        assertEquals(listOf("kept"), b.read("b", null).entries.map { it.message })
    }

    @Test fun theLeastRecentlyUsedAppIsDroppedFirst() {
        val b = buf(maxApps = 2)
        b.err("a", "a", at = 1)
        b.err("b", "b", at = 2)
        b.read("a", null) // a is used again, so b is the oldest
        b.err("c", "c", at = 3)
        assertEquals(1, b.read("a", null).entries.size)
        assertTrue(b.read("b", null).entries.isEmpty())
        assertEquals(1, b.read("c", null).entries.size)
    }

    @Test fun localUrlLeavesTheOwnOriginOutOfAUrl() {
        val origin = "https://abc.app.barebone.internal"
        assertEquals("main.js", DevelopLogs.localUrl("$origin/main.js", origin))
        assertEquals("js/app.js?v=2", DevelopLogs.localUrl("$origin/js/app.js?v=2", origin))
        assertEquals("/", DevelopLogs.localUrl("$origin/", origin))
        assertEquals("/", DevelopLogs.localUrl(origin, origin))
        assertEquals("https://cdn.example/lib.js", DevelopLogs.localUrl("https://cdn.example/lib.js", origin))
        assertEquals("https://abc.app.barebone.internal.evil.example/x.js", DevelopLogs.localUrl("https://abc.app.barebone.internal.evil.example/x.js", origin))
        assertNull(DevelopLogs.localUrl(null, origin))
        assertNull(DevelopLogs.localUrl("", origin))
    }
}
