package app.deft.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetEventsTest {
    @Test
    fun passiveEventsReachAWidget() {
        for (e in listOf("net.data", "net.closed", "ble.characteristic", "sensors.reading", "contacts.changed", "location.fix")) {
            assertTrue(e, WidgetEvents.allowed(e))
        }
    }

    @Test
    fun inboundAndUserActionEventsNeverReachAWidget() {
        for (e in listOf(
            "alarms.fired", "notifications.action",
            "push.message", "android.tiles.clicked", "share.received", "share.viewReceived", "nfc.tag",
            "clipboard.changed", "background.trigger", "android.role.assistant.invoked", "media.action",
        )) {
            assertFalse(e, WidgetEvents.allowed(e))
        }
    }
}
