package app.barebone.agent

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsCreateGuardTest {
    @Test fun knownPurposesPass() {
        assertNull(AgentTabRules.createGuard())
        assertNull(AgentTabRules.createGuard("app"))
        assertNull(AgentTabRules.createGuard("Widget"))
        assertNull(AgentTabRules.createGuard("tools"))
    }

    @Test fun badPurposeIsRejected() {
        assertTrue(AgentTabRules.createGuard("gadget")!!.contains("purpose"))
    }
}
