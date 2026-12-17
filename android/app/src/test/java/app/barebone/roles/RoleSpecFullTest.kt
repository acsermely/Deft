package app.barebone.roles

import app.barebone.catalog.Capability
import app.barebone.catalog.Risk
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of RoleSpecTest about capabilities only the full build has. */
class RoleSpecFullTest {
    @Test
    fun deviceAdminIsExclusiveSpecial() {
        assertEquals(Risk.SPECIAL, Capability.DEVICE_ADMIN.risk)
        assertEquals("device-admin", Capability.DEVICE_ADMIN.exclusiveGroup)
        assertTrue(RoleComponent.entries.none { it.cap == Capability.DEVICE_ADMIN })
    }

    @Test
    fun keyboardServiceIsDisabledUntilAHolderExists() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val service = manifest.substringAfter("android:name=\".ime.BareboneInputMethodService\"").substringBefore("</service>")
        assertTrue("android:enabled=\"false\"" in service)
        assertTrue("android.permission.BIND_INPUT_METHOD" in service)
        assertTrue("@xml/method" in service)
        assertTrue(File("src/main/res/xml/method.xml").exists())
        assertEquals(Capability.IME, RoleComponent.IME_SERVICE.cap)
        assertEquals("app.barebone.ime.BareboneInputMethodService", RoleComponent.IME_SERVICE.className)
    }

    @Test
    fun paymentServiceIsEnabledOnlyForTheHolder() {
        assertEquals("app.barebone.nfc.BarebonePaymentApduService", RoleComponent.PAYMENT_HCE_SERVICE.className)
        assertEquals(setOf(RoleComponent.PAYMENT_HCE_SERVICE, RoleComponent.BROWSER_VIEW), RoleSpec.enabledComponents(setOf("hce-payment")))
        assertEquals(setOf(RoleComponent.BROWSER_VIEW), RoleSpec.enabledComponents(setOf("nfc.hce")))
    }
}
