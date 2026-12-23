package app.barebone.ui

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.barebone.bridge.BridgeConfirms
import app.barebone.bridge.ConfirmChoice
import app.barebone.bridge.DevelopReview
import app.barebone.ui.confirm.ConfirmActivity
import app.barebone.ui.develop.DevelopApplyActivity
import app.barebone.ui.develop.DevelopRequests
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Turning the phone rebuilds a question's screen. That is not an answer; closing the screen is a "no". */
@RunWith(AndroidJUnit4::class)
class TurnPhoneDeviceTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun aConfirmQuestionSurvivesTurning() {
        val answer = BridgeConfirms.register("turn-confirm")
        val intent = Intent(context, ConfirmActivity::class.java)
            .putExtra(ConfirmActivity.EXTRA_REQUEST_ID, "turn-confirm")
            .putExtra(ConfirmActivity.EXTRA_APP_NAME, "Test")
            .putExtra(ConfirmActivity.EXTRA_TITLE, "Test question")
            .putExtra(ConfirmActivity.EXTRA_MESSAGE, "Nothing happens")
        ActivityScenario.launch<ConfirmActivity>(intent).use { screen ->
            screen.recreate()
            assertFalse(answer.isCompleted)
            screen.onActivity { it.finish() }
            assertEquals(ConfirmChoice.DENY, runBlocking { withTimeout(5_000) { answer.await() } })
        }
    }

    @Test
    fun theApplyScreenSurvivesTurning() {
        val review = DevelopReview("none", "Test", "test", "Test", emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        val answer = DevelopRequests.registerApply("turn-apply", review)
        ActivityScenario.launch<DevelopApplyActivity>(DevelopApplyActivity.intent(context, "turn-apply")).use { screen ->
            screen.recreate()
            assertEquals(Lifecycle.State.RESUMED, screen.state)
            assertFalse(answer.isCompleted)
            screen.onActivity { it.finish() }
            assertEquals(false, runBlocking { withTimeout(5_000) { answer.await() } })
        }
        DevelopRequests.forgetApply("turn-apply")
    }
}
