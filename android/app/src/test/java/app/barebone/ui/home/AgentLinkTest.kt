package app.barebone.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentLinkTest {
    @Test
    fun onlyTheFragmentDiffersFromTheStartAddress() {
        assertEquals("https://agent.example/#ask", AgentLink.url("https://agent.example/", AgentLink.ASK))
        assertEquals("https://agent.example/a?b=1#listen", AgentLink.url("https://agent.example/a?b=1#old", AgentLink.LISTEN))
        assertNull(AgentLink.url("https://agent.example/", null))
    }
}
