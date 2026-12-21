package app.barebone.ui.agentapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPreviewControllerTest {
    private val c = AgentPreviewController()

    @Test
    fun theUsersButtonOpensAndStaysOpen() {
        c.userOpen("clock")
        assertEquals(AgentPreviewController.State(open = true, agentOpened = false), c.state.value)
        c.agentHeldChanged(emptySet(), "clock")
        assertTrue(c.isOpen)
        c.close()
        assertFalse(c.isOpen)
    }

    @Test
    fun withoutAnAppThereIsNothingToOpen() {
        c.userOpen(null)
        assertFalse(c.isOpen)
        assertFalse(c.agentRequest("clock", null))
        assertFalse(c.isOpen)
    }

    @Test
    fun anAgentRequestOpensItsOwnTabAndWaitsForOthers() {
        assertFalse(c.agentRequest("clock", "notes"))
        assertFalse(c.isOpen)
        assertTrue(c.agentRequest("clock", "clock"))
        assertEquals(AgentPreviewController.State(open = true, agentOpened = true), c.state.value)
    }

    @Test
    fun aPreviewTheAgentOpenedClosesWhenItLetsGo() {
        c.agentRequest("clock", "clock")
        c.agentHeldChanged(setOf("clock"), "clock")
        assertTrue(c.isOpen)
        c.agentHeldChanged(emptySet(), "clock")
        assertFalse(c.isOpen)
        assertFalse(c.state.value.agentOpened)
    }

    @Test
    fun aPreviewTheUserOpenedIsNeverClosedByTheAgentLettingGo() {
        c.userOpen("clock")
        // The agent asks for the preview that is already open: it stays the user's.
        c.agentRequest("clock", "clock")
        assertEquals(AgentPreviewController.State(open = true, agentOpened = false), c.state.value)
        c.agentHeldChanged(emptySet(), "clock")
        assertTrue(c.isOpen)
    }

    @Test
    fun changingTabResets() {
        c.agentRequest("clock", "clock")
        c.reset()
        assertEquals(AgentPreviewController.State(), c.state.value)
    }
}
