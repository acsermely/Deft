package app.barebone.ui.setup

import app.barebone.ui.setup.SetupSteps.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupStepsTest {
    private fun status(home: Boolean = false, browser: Boolean = false, available: Boolean = true) =
        SetupSteps.Status(home, browser, available)

    @Test
    fun movesToTheNextStepAsEachRoleIsHeld() {
        assertEquals(Step.HOME, SetupSteps.current(status(), emptySet()))
        assertEquals(Step.BROWSER, SetupSteps.current(status(home = true), emptySet()))
        assertEquals(Step.BUILD, SetupSteps.current(status(home = true, browser = true), emptySet()))
    }

    @Test
    fun skippedStepsArePassedOverButNotDone() {
        assertEquals(Step.BROWSER, SetupSteps.current(status(), setOf(Step.HOME)))
        assertEquals(Step.BUILD, SetupSteps.current(status(home = true), setOf(Step.BROWSER)))
        assertFalse(SetupSteps.done(Step.BROWSER, status(home = true)))
    }

    @Test
    fun starterAppsAreAddedOnceAndOnlyAfterSetupAsked() {
        val store = SetupSteps.STORE_ORIGIN
        val agent = app.barebone.ui.home.AgentLink.ORIGIN
        assertEquals(emptyList<String>(), StarterApps.pending(wanted = false, done = emptySet()))
        // The Agent last: the newest row is the first in the dock.
        assertEquals(listOf(store, agent), StarterApps.pending(wanted = true, done = emptySet()))
        assertEquals(listOf(agent), StarterApps.pending(wanted = true, done = setOf(store)))
        assertEquals(emptyList<String>(), StarterApps.pending(wanted = true, done = setOf(store, agent)))
    }

    @Test
    fun theLastStepAsksOnlyForWhatTheAgentDeclares() {
        val manifest = java.io.File("../../samples/agent/manifest.json").readText()
        for (id in SetupSteps.BUILD_CAPABILITIES) assertTrue(id, manifest.contains("\"$id\""))
    }

    @Test
    fun homeBringsSetupBackOnlyAroundARolePrompt() {
        val idle = SetupReturn()
        assertFalse(idle.shouldReturn(1_000))
        assertFalse(idle.resultArrived(1_000).shouldReturn(1_000))

        val prompt = idle.armed(1_000)
        assertTrue(prompt.shouldReturn(60_000))
        assertFalse(prompt.shouldReturn(1_000 + SetupReturn.PROMPT_OPEN_MS + 1))

        val back = prompt.resultArrived(10_000)
        assertTrue(back.shouldReturn(10_000 + SetupReturn.AFTER_RESULT_MS))
        assertFalse(back.shouldReturn(10_001 + SetupReturn.AFTER_RESULT_MS))
    }
}
