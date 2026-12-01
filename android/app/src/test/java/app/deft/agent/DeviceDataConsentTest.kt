package app.deft.agent

import app.deft.catalog.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDataConsentTest {
    private val sms = listOf(Capability.SMS_READ)

    @Test
    fun asksForPreviewEvalAndDebugOnAppsWithPersonalData() {
        assertTrue(DeviceDataConsent.needsAsk("apps.preview", emptySet(), sms))
        assertTrue(DeviceDataConsent.needsAsk("apps.eval", emptySet(), sms))
        // apps.debug returns console lines from the app's real runs.
        assertTrue(DeviceDataConsent.needsAsk("apps.debug", emptySet(), sms))
        // Other tools, and apps without personal-data capabilities, never ask.
        assertFalse(DeviceDataConsent.needsAsk("apps.verify", emptySet(), sms))
        assertFalse(DeviceDataConsent.needsAsk("apps.preview", emptySet(), emptyList()))
    }

    @Test
    fun aYesCoversWhatItNamedAndNothingAdded() {
        assertFalse(DeviceDataConsent.needsAsk("apps.preview", setOf(Capability.SMS_READ), sms))
        assertTrue(DeviceDataConsent.needsAsk("apps.preview", setOf(Capability.SMS_READ), sms + Capability.CONTACTS_READ))
    }

    @Test
    fun onlyPersonalDataCapabilitiesCount() {
        val declared = listOf(Capability.BLUETOOTH_BLE_PERIPHERAL, Capability.SMS_READ, Capability.TORCH, Capability.LOCATION, Capability.SMS_READ)
        assertEquals(listOf(Capability.SMS_READ, Capability.LOCATION), DeviceDataConsent.sensitive(declared))
    }

    @Test
    fun questionNamesTheAppItsDataAndTheModel() {
        val text = DeviceDataConsent.question("Inbox", listOf(Capability.SMS_READ, Capability.CONTACTS_READ), "some/model")
        assertTrue(text, text.contains("Inbox can use: Read SMS, Read contacts."))
        assertTrue(text, text.contains("your AI provider (some/model)"))
        assertTrue(DeviceDataConsent.question("", sms, "m").startsWith("To test this app"))
    }
}
