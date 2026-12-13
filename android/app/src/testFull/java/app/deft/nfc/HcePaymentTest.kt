package app.deft.nfc

import app.deft.catalog.BridgeCatalog
import app.deft.catalog.Capability
import app.deft.catalog.Risk
import app.deft.roles.RoleComponent
import app.deft.roles.RoleSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The payment card service's static rules; it exists only in the full build (src/full). */
class HcePaymentTest {
    @Test
    fun paymentPlaceholderIsValidAndDistinct() {
        assertEquals(HceRouting.PAYMENT_PLACEHOLDER_AID, HceRouting.normalizeAid(HceRouting.PAYMENT_PLACEHOLDER_AID))
        assertNotEquals(HceRouting.PLACEHOLDER_AID, HceRouting.PAYMENT_PLACEHOLDER_AID)
        val ppse = "325041592E5359532E4444463031"
        assertEquals(
            listOf(ppse, HceRouting.PAYMENT_PLACEHOLDER_AID),
            HceRouting.withPlaceholder(listOf(ppse, HceRouting.PAYMENT_PLACEHOLDER_AID), HceRouting.PAYMENT_PLACEHOLDER_AID),
        )
    }

    @Test
    fun paymentServiceXmlIsPaymentCategoryAndNeedsUnlock() {
        val xml = File("src/full/res/xml/apduservice_payment.xml").readText()
        assertTrue("android:category=\"payment\"" in xml)
        assertTrue("android:requireDeviceUnlock=\"true\"" in xml)
        assertTrue("android:name=\"${HceRouting.PAYMENT_PLACEHOLDER_AID}\"" in xml)
        assertTrue("android:apduServiceBanner=" in xml)
    }

    @Test
    fun paymentServiceIsDisabledUntilAHolderExists() {
        val manifest = File("src/full/AndroidManifest.xml").readText()
        val service = manifest.substringAfter("android:name=\".nfc.DeftPaymentApduService\"").substringBefore("</service>")
        assertTrue("android:enabled=\"false\"" in service)
        assertTrue("android.permission.BIND_NFC_SERVICE" in service)
        assertTrue("@xml/apduservice_payment" in service)
        assertEquals("app.deft.nfc.DeftPaymentApduService", RoleComponent.PAYMENT_HCE_SERVICE.className)
        assertEquals(setOf(RoleComponent.PAYMENT_HCE_SERVICE), RoleSpec.enabledComponents(setOf("hce-payment")))
        assertTrue(RoleSpec.enabledComponents(setOf("nfc.hce")).isEmpty())
    }

    @Test
    fun paymentMethodsNeedTheSpecialGrant() {
        val cap = Capability.NFC_HCE_PAYMENT
        assertEquals(Risk.SPECIAL, cap.risk)
        assertEquals("hce-payment", cap.exclusiveGroup)
        assertTrue(cap.available)
        for (m in listOf("nfc.paymentRegister", "nfc.paymentUnregister", "nfc.paymentRespond")) {
            assertEquals(m, cap, BridgeCatalog.capabilityFor(m))
        }
    }
}
