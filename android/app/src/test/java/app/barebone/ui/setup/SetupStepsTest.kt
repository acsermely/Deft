package app.barebone.ui.setup

import app.barebone.ui.setup.SetupSteps.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupStepsTest {
    private fun status(home: Boolean = false, browser: Boolean = false, available: Boolean = true, links: Boolean = true, claimers: Int = 2) =
        SetupSteps.Status(home, browser, available, links, claimers)

    @Test
    fun movesToTheNextStepAsEachRoleIsHeld() {
        assertEquals(Step.HOME, SetupSteps.current(status(), emptySet()))
        assertEquals(Step.BROWSER, SetupSteps.current(status(home = true), emptySet()))
        assertEquals(Step.LINKS, SetupSteps.current(status(home = true, browser = true), emptySet()))
        assertNull(SetupSteps.current(status(home = true, browser = true, claimers = 0), emptySet()))
    }

    @Test
    fun skippedStepsArePassedOverButNotDone() {
        assertEquals(Step.BROWSER, SetupSteps.current(status(), setOf(Step.HOME)))
        assertEquals(Step.LINKS, SetupSteps.current(status(home = true), setOf(Step.BROWSER)))
        assertNull(SetupSteps.current(status(home = true), setOf(Step.BROWSER, Step.LINKS)))
        assertFalse(SetupSteps.done(Step.BROWSER, status(home = true)))
    }

    @Test
    fun theLinkStepNeedsAndroid12() {
        val old = status(home = true, browser = true, links = false)
        assertNull(SetupSteps.current(old, emptySet()))
        assertEquals(listOf(Step.HOME, Step.BROWSER), SetupSteps.visible(old))
        assertEquals(Step.entries.toList(), SetupSteps.visible(status()))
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
        assertFalse(back.disarmed().shouldReturn(10_000))
    }
}
