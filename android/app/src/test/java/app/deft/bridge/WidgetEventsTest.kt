package app.deft.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetEventsTest {
    @Test
    fun passiveEventsReachAWidget() {
        for (e in listOf("net.data", "net.closed", "bluetooth.bleCharacteristic", "sensors.reading", "contacts.changed", "location.fix")) {
            assertTrue(e, WidgetEvents.allowed(e))
        }
    }

    @Test
    fun inboundAndUserActionEventsNeverReachAWidget() {
        for (e in listOf(
            "alarms.fired", "notify.action",
            "push.message", "tile.clicked", "intents.shareReceived", "intents.viewReceived", "nfc.tag",
            "clipboard.changed", "background.trigger", "assist.invoked", "media.action",
        )) {
            assertFalse(e, WidgetEvents.allowed(e))
        }
    }
}
