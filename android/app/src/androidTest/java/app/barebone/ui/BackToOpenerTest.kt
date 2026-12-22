package app.barebone.ui

import android.app.Activity
import android.content.Intent
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.barebone.BareboneApp
import app.barebone.TestMyApps
import app.barebone.ui.develop.OpenerReturn
import app.barebone.ui.host.WebViewHostActivity
import app.barebone.ui.workspace.WorkspaceLaunchActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Back from an app that `develop.open` started returns to the app that opened it; after that, and otherwise, it leaves. */
class BackToOpenerTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = BareboneApp.instance
    private val slugs = listOf("back-opener", "back-opened")

    private fun resumedApp(): String? {
        var id: String? = null
        inst.runOnMainSync {
            id = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<WebViewHostActivity>().firstOrNull()?.intent?.getStringExtra(WebViewHostActivity.EXTRA_WEB_APP_ID)
        }
        return id
    }

    private fun waitFor(id: String) {
        val end = System.currentTimeMillis() + 10_000
        while (resumedApp() != id && System.currentTimeMillis() < end) Thread.sleep(100)
        assertEquals(id, resumedApp())
        Thread.sleep(1_500) // the page itself, which Back asks first
    }

    private fun start(i: Intent) = inst.targetContext.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun back() {
        inst.uiAutomation.executeShellCommand("input keyevent ${KeyEvent.KEYCODE_BACK}").close()
        Thread.sleep(2_000)
    }

    @After fun clean() {
        inst.runOnMainSync {
            for (s in Stage.values()) ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(s).forEach(Activity::finishAndRemoveTask)
        }
        runBlocking { slugs.forEach { TestMyApps.remove(it) } }
    }

    @Test fun cancellingTheConsentScreenReturnsToTheOpener() {
        val opener = runBlocking { app.myApps.create(slugs[0]); app.repository.ensureWorkspaceApp(slugs[0]).id }
        runBlocking {
            app.myApps.create(slugs[1])
            val manifest = java.io.File(app.myApps.projectDir(slugs[1]), "manifest.json")
            val json = org.json.JSONObject(manifest.readText())
            json.put("capabilities", org.json.JSONArray().put(org.json.JSONObject().put("id", "contacts.read").put("reason", "Shows the names of your contacts")))
            manifest.writeText(json.toString())
            app.repository.ensureWorkspaceApp(slugs[1])
        }
        start(WebViewHostActivity.intent(inst.targetContext, opener))
        waitFor(opener)
        val opened = OpenerReturn.expect(opener)
        start(WorkspaceLaunchActivity.intent(inst.targetContext, slugs[1], returnTo = opener))
        Thread.sleep(4_000)
        assertEquals(null, resumedApp())
        assertEquals(false, opened.isCompleted)
        back()
        waitFor(opener)
        assertEquals(false, runBlocking { opened.await() })
    }

    @Test fun backReturnsToTheOpenerOnce() {
        val (opener, opened) = runBlocking { slugs.map { app.myApps.create(it); app.repository.ensureWorkspaceApp(it).id } }
        start(WebViewHostActivity.intent(inst.targetContext, opener))
        waitFor(opener)
        start(WorkspaceLaunchActivity.intent(inst.targetContext, slugs[1], returnTo = opener))
        waitFor(opened)
        back()
        waitFor(opener)
        back()
        assertNotEquals(opened, resumedApp())
        // Opened from the home screen instead: Back does not lead to the opener.
        start(WorkspaceLaunchActivity.intent(inst.targetContext, slugs[1]))
        waitFor(opened)
        back()
        assertNotEquals(opener, resumedApp())
    }
}
