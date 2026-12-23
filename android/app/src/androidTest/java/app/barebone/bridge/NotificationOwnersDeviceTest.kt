package app.barebone.bridge

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.core.app.RemoteInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.barebone.BareboneApp
import app.barebone.ui.home.HomeActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A tap, a button or a reply reaches the app that posted the notification, even when two apps use the same notification
 * id and Android's request codes for them are equal. It fires the notifications' own intents: nothing is tapped or typed,
 * so no other app's notification can be touched.
 */
@RunWith(AndroidJUnit4::class)
class NotificationOwnersDeviceTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val repo get() = BareboneApp.instance.repository

    // "Aa" and "BB" have the same hash code, so every request code of the two apps is the same too.
    private val apps = listOf("owner-test-Aa", "owner-test-BB")

    @Before
    fun post() {
        assertEquals(apps[0].hashCode(), apps[1].hashCode())
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        for (app in apps) {
            val spec = NotifySpec.Post(
                id = "same", channel = NotifySpec.DEFAULT_CHANNEL, title = app, body = "Test", url = null,
                actions = listOf(NotifySpec.Action("ok", "OK", open = false)),
                reply = NotifySpec.Reply("reply", "Answer", "Reply"),
                progress = null, ongoing = false, silent = true, group = null, imageBase64 = null,
            )
            OriginNotifications.post(context, app, app, spec)
        }
    }

    @After
    fun clean() = runBlocking {
        for (app in apps) {
            OriginNotifications.cancel(context, app, "same")
            repo.takePendingEvents(app)
            manager.deleteNotificationChannel(NotifySpec.androidChannelId(app, NotifySpec.DEFAULT_CHANNEL))
        }
    }

    private suspend fun shown(app: String): StatusBarNotification = withTimeout(5_000) {
        var found: StatusBarNotification? = null
        while (found == null) {
            found = manager.activeNotifications.firstOrNull { it.tag == NotifySpec.tag(app, "same") }
            if (found == null) delay(50)
        }
        found
    }

    private suspend fun event(app: String): String = withTimeout(10_000) {
        var rows = repo.takePendingEvents(app)
        while (rows.isEmpty()) {
            delay(100)
            rows = repo.takePendingEvents(app)
        }
        rows.single().payloadJson
    }

    private fun Notification.button(title: String) = actions.first { it.title.toString() == title }

    @Test
    fun repliesReachTheirOwnApp() = runBlocking {
        for (app in apps) {
            val action = shown(app).notification.button("Reply")
            val intent = Intent()
            val input = RemoteInput.Builder(action.remoteInputs.single().resultKey).build()
            RemoteInput.addResultsToIntent(arrayOf(input), intent, Bundle().apply { putCharSequence(input.resultKey, "for $app") })
            action.actionIntent.send(context, 0, intent)
            assertEquals("""{"id":"same","action":"reply","reply":"for $app"}""", event(app))
            for (other in apps - app) assertTrue(repo.takePendingEvents(other).isEmpty())
            withTimeout(5_000) { while (manager.activeNotifications.any { it.tag == NotifySpec.tag(app, "same") }) delay(50) }
        }
    }

    @Test
    fun buttonsReachTheirOwnApp() = runBlocking {
        for (app in apps) {
            shown(app).notification.button("OK").actionIntent.send()
            assertEquals("""{"id":"same","action":"ok"}""", event(app))
            for (other in apps - app) assertTrue(repo.takePendingEvents(other).isEmpty())
        }
    }

    @Test
    fun tapsOpenTheirOwnApp() {
        val options = ActivityOptions.makeBasic().apply {
            if (Build.VERSION.SDK_INT >= 34) {
                pendingIntentBackgroundActivityStartMode = ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
        }.toBundle()
        // From an open screen, as Android lets only a visible app start another.
        ActivityScenario.launch(HomeActivity::class.java).use {
            runBlocking {
                for (app in apps) {
                    val tap: PendingIntent = shown(app).notification.contentIntent
                    tap.send(context, 0, null, null, null, null, options)
                    assertEquals("""{"id":"same","action":"tap"}""", event(app))
                    for (other in apps - app) assertTrue(repo.takePendingEvents(other).isEmpty())
                }
            }
        }
    }
}
