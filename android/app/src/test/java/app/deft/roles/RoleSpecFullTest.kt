package app.deft.roles

import app.deft.catalog.Capability
import app.deft.catalog.Risk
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
    fun lockIsLimitedToOnceEvery30Seconds() {
        val t = 1_700_000_000_000L
        assertTrue(RoleSpec.lockAllowed(null, t))
        assertFalse(RoleSpec.lockAllowed(t, t))
        assertFalse(RoleSpec.lockAllowed(t, t + 29_999))
        assertTrue(RoleSpec.lockAllowed(t, t + 30_000))
        assertTrue("clock went back", RoleSpec.lockAllowed(t, t - 1))
    }

    @Test
    fun deviceAdminDeclaresOnlyForceLock() {
        val file = File("src/main/res/xml/device_admin.xml")
        assertTrue("missing ${file.absolutePath}", file.isFile)
        val text = file.readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        val policies = Regex("<([a-z-]+)\\s*/>").findAll(text.substringAfter("<uses-policies>").substringBefore("</uses-policies>"))
            .map { it.groupValues[1] }.toList()
        assertEquals(listOf("force-lock"), policies)
        assertFalse("wipe-data" in text)
    }

    @Test
    fun deviceAdminIsExclusiveSpecial() {
        assertEquals(Risk.SPECIAL, Capability.DEVICE_ADMIN.risk)
        assertEquals("device-admin", Capability.DEVICE_ADMIN.exclusiveGroup)
        assertTrue(RoleComponent.entries.none { it.cap == Capability.DEVICE_ADMIN })
    }

    @Test
    fun keyboardServiceIsDisabledUntilAHolderExists() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val service = manifest.substringAfter("android:name=\".ime.DeftInputMethodService\"").substringBefore("</service>")
        assertTrue("android:enabled=\"false\"" in service)
        assertTrue("android.permission.BIND_INPUT_METHOD" in service)
        assertTrue("@xml/method" in service)
        assertTrue(File("src/main/res/xml/method.xml").exists())
        assertEquals(Capability.IME, RoleComponent.IME_SERVICE.cap)
        assertEquals("app.deft.ime.DeftInputMethodService", RoleComponent.IME_SERVICE.className)
    }

    @Test
    fun paymentServiceIsEnabledOnlyForTheHolder() {
        assertEquals("app.deft.nfc.DeftPaymentApduService", RoleComponent.PAYMENT_HCE_SERVICE.className)
        assertEquals(setOf(RoleComponent.PAYMENT_HCE_SERVICE), RoleSpec.enabledComponents(setOf("hce-payment")))
        assertTrue(RoleSpec.enabledComponents(setOf("nfc.hce")).isEmpty())
    }
}
