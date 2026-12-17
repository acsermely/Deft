package app.barebone.nfc

import app.barebone.catalog.BridgeCatalog
import app.barebone.catalog.Capability
import app.barebone.catalog.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The payment card service's static rules; it lives in src/main. */
class HcePaymentTest {
    init {
        app.barebone.bridge.BridgeModules.install(listOf(app.barebone.bridge.payments.PaymentsProvider()))
    }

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
        val xml = File("src/main/res/xml/apduservice_payment.xml").readText()
        assertTrue("android:category=\"payment\"" in xml)
        assertTrue("android:requireDeviceUnlock=\"true\"" in xml)
        assertTrue("android:name=\"${HceRouting.PAYMENT_PLACEHOLDER_AID}\"" in xml)
        assertTrue("android:apduServiceBanner=" in xml)
    }

    @Test
    fun paymentServiceIsDisabledUntilAHolderExists() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val service = manifest.substringAfter("android:name=\"app.barebone.nfc.BarebonePaymentApduService\"").substringBefore("</service>")
        assertTrue("android:enabled=\"false\"" in service)
        assertTrue("android.permission.BIND_NFC_SERVICE" in service)
        assertTrue("@xml/apduservice_payment" in service)
    }

    @Test
    fun paymentMethodsNeedTheSpecialGrant() {
        val cap = Capability.NFC_HCE_PAYMENT
        assertEquals(Risk.SPECIAL, cap.risk)
        assertEquals("hce-payment", cap.exclusiveGroup)
        assertTrue(cap.available)
        for (m in listOf("android.nfc.payment.register", "android.nfc.payment.unregister", "android.nfc.payment.respond")) {
            assertEquals(m, cap, BridgeCatalog.capabilityFor(m))
        }
    }
}
