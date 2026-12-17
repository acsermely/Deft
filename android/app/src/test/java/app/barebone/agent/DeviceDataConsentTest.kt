package app.barebone.agent

import app.barebone.catalog.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceDataConsentTest {
    private val sensitive = listOf(Capability.CONTACTS_WRITE)

    @Test
    fun asksForPreviewEvalAndDebugOnAppsWithPersonalData() {
        assertTrue(DeviceDataConsent.needsAsk("apps.preview", emptySet(), sensitive))
        assertTrue(DeviceDataConsent.needsAsk("apps.eval", emptySet(), sensitive))
        // apps.debug returns console lines from the app's real runs.
        assertTrue(DeviceDataConsent.needsAsk("apps.debug", emptySet(), sensitive))
        // Other tools, and apps without personal-data capabilities, never ask.
        assertFalse(DeviceDataConsent.needsAsk("apps.verify", emptySet(), sensitive))
        assertFalse(DeviceDataConsent.needsAsk("apps.preview", emptySet(), emptyList()))
    }

    @Test
    fun aYesCoversWhatItNamedAndNothingAdded() {
        assertFalse(DeviceDataConsent.needsAsk("apps.preview", setOf(Capability.CONTACTS_WRITE), sensitive))
        assertTrue(DeviceDataConsent.needsAsk("apps.preview", setOf(Capability.CONTACTS_WRITE), sensitive + Capability.CONTACTS_READ))
    }

    @Test
    fun onlyPersonalDataCapabilitiesCount() {
        val declared = listOf(Capability.BLUETOOTH_BLE_PERIPHERAL, Capability.CONTACTS_WRITE, Capability.TORCH, Capability.LOCATION, Capability.CONTACTS_WRITE)
        assertEquals(listOf(Capability.CONTACTS_WRITE, Capability.LOCATION), DeviceDataConsent.sensitive(declared))
    }

    @Test
    fun questionNamesTheAppItsDataAndTheModel() {
        val text = DeviceDataConsent.question("Inbox", listOf(Capability.CONTACTS_WRITE, Capability.CONTACTS_READ), "some/model")
        assertTrue(text, text.contains("Inbox can use: Change contacts, Read contacts."))
        assertTrue(text, text.contains("your AI provider (some/model)"))
        assertTrue(DeviceDataConsent.question("", sensitive, "m").startsWith("To test this app"))
    }
}
