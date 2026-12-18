package app.barebone.ui.setup

import app.barebone.ui.setup.SetupSteps.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupStepsTest {
    private fun status(home: Boolean = false, browser: Boolean = false, available: Boolean = true, store: Boolean = false) =
        SetupSteps.Status(home, browser, available, store)

    @Test
    fun movesToTheNextStepAsEachRoleIsHeld() {
        assertEquals(Step.HOME, SetupSteps.current(status(), emptySet()))
        assertEquals(Step.BROWSER, SetupSteps.current(status(home = true), emptySet()))
        assertEquals(Step.STORE, SetupSteps.current(status(home = true, browser = true), emptySet()))
        assertNull(SetupSteps.current(status(home = true, browser = true, store = true), emptySet()))
    }

    @Test
    fun storeInstallLinkCarriesTheStoreAddress() {
        assertEquals(
            "${SetupSteps.STORE_ORIGIN}/",
            app.barebone.workspace.InstallLink.source(SetupSteps.STORE_INSTALL_LINK),
        )
    }

    @Test
    fun skippedStepsArePassedOverButNotDone() {
        assertEquals(Step.BROWSER, SetupSteps.current(status(), setOf(Step.HOME)))
        assertEquals(Step.STORE, SetupSteps.current(status(home = true), setOf(Step.BROWSER)))
        assertNull(SetupSteps.current(status(home = true), setOf(Step.BROWSER, Step.STORE)))
        assertFalse(SetupSteps.done(Step.BROWSER, status(home = true)))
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
