package app.barebone.background

import app.barebone.TestProviders
import app.barebone.catalog.BridgeCatalog
import app.barebone.catalog.Capability
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundPolicyTest {
    init {
        TestProviders.install()
    }

    private val none = JsonObject(emptyMap())

    private fun needs(method: String, args: JsonObject = none): Boolean {
        val cap = BridgeCatalog.capabilityFor(method)
        assertNotNull("unmapped $method", cap)
        return BackgroundPolicy.needsForeground(method, args, cap!!)
    }

    @Test
    fun promptsNeedTheForeground() {
        // confirm-each capabilities
        // always confirmed
        assertTrue(needs("nfc.makeReadOnly"))
        assertTrue(needs("keystore.delete"))
        assertTrue(needs("wifi.suggest"))
    }

    @Test
    fun screensAndPickersNeedTheForeground() {
        for (m in BackgroundPolicy.UI_METHODS) assertTrue(m, needs(m))
        assertTrue(needs("files.pickTree"))
        assertTrue(needs("android.intents.startForResult"))
        assertTrue(needs("auth.start"))
        assertTrue(needs("dnd.requestAccess"))
        assertTrue(needs("foreground.start"))
    }

    @Test
    fun quietMethodsAreAllowed() {
        assertFalse(needs("contacts.list"))
        assertFalse(needs("notifications.post"))
        assertFalse(needs("alarms.schedule"))
        assertFalse(needs("background.done"))
        assertFalse(needs("device.id"))
        assertFalse(needs("auth.prepare"))
        // A run may change or end the app's service, never start one.
        assertFalse(needs("foreground.update"))
        assertFalse(needs("foreground.stop"))
    }

    @Test
    fun everyUiMethodIsARealMethod() {
        for (m in BackgroundPolicy.UI_METHODS) assertNotNull(m, BridgeCatalog.capabilityFor(m))
    }

    @Test
    fun declaredTriggers() {
        val triggers = listOf("boot", "periodic:30")
        assertTrue(BackgroundPolicy.declares(triggers, "boot"))
        assertTrue(BackgroundPolicy.declares(triggers, RunnerQueue.PERIODIC))
        assertFalse(BackgroundPolicy.declares(triggers, "network"))
        assertFalse(BackgroundPolicy.declares(listOf("boot"), RunnerQueue.PERIODIC))
        assertFalse(BackgroundPolicy.declares(triggers, "periodic:30"))
        assertEquals(30, BackgroundPolicy.periodicMinutes(triggers))
        assertNull(BackgroundPolicy.periodicMinutes(listOf("boot")))
    }

    @Test
    fun backgroundCapabilityIsMedium() {
        assertEquals("background", Capability.BACKGROUND.id)
        assertEquals(app.barebone.catalog.Risk.MEDIUM, Capability.BACKGROUND.risk)
        assertEquals(Capability.BACKGROUND, BridgeCatalog.capabilityFor("background.done"))
    }
}
