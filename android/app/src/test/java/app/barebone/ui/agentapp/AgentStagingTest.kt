package app.barebone.ui.agentapp

import app.barebone.agent.AgentAttachment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentStagingTest {
    private fun file(id: Long) = AgentAttachment.Text(id, "f$id.txt", "x", false)

    @After
    fun clean() {
        AgentStaging.clear("a")
        AgentStaging.clear("b")
    }

    @Test
    fun filesStayPerTabAndAreCapped() {
        for (i in 1L..4L) assertTrue(AgentStaging.add("a", file(i)))
        assertFalse(AgentStaging.add("a", file(5)))
        assertEquals(0, AgentStaging.room("a"))
        assertEquals(4, AgentStaging.room("b"))
        AgentStaging.remove("a", 2)
        assertEquals(listOf(1L, 3L, 4L), AgentStaging.of("a").map { it.id })
        assertEquals(1, AgentStaging.room("a"))
        AgentStaging.clear("a")
        assertTrue(AgentStaging.of("a").isEmpty())
        assertTrue("a" !in AgentStaging.staged.value)
    }

    @Test
    fun dictationJoinsAfterTheDraft() {
        assertEquals("hello", AgentVoice.joinDictation("", "hello"))
        assertEquals("hello", AgentVoice.joinDictation("   ", "hello"))
        assertEquals("one two", AgentVoice.joinDictation("one ", "two"))
    }
}
