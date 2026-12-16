package app.deft.nfc

import app.deft.catalog.BridgeCatalog
import app.deft.catalog.Capability
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Routing state and the card emulation service's static rules. */
class HceRoutingTest {
    @Test
    fun onlyTheAppThatGotTheCommandAnswersItOnce() = runBlocking {
        val pending = HcePending()
        val (id, deferred) = pending.open("holder")
        assertFalse(pending.respond("other", id, byteArrayOf(0x90.toByte(), 0x00)))
        assertFalse(pending.respond("holder", "unknown", byteArrayOf(0x90.toByte(), 0x00)))
        assertTrue(pending.respond("holder", id, byteArrayOf(0x90.toByte(), 0x00)))
        assertFalse("second answer", pending.respond("holder", id, byteArrayOf(0x6A, 0x82.toByte())))
        assertArrayEquals(byteArrayOf(0x90.toByte(), 0x00), deferred.await())
        pending.close(id)
        assertEquals(0, pending.size)
        assertFalse("expired", pending.respond("holder", id, byteArrayOf(0x90.toByte(), 0x00)))
    }

    @Test
    fun requestIdsAreUnique() {
        val pending = HcePending()
        val ids = List(50) { pending.open("holder").first }.toSet()
        assertEquals(50, ids.size)
    }

    @Test
    fun placeholderIsValidAndAddedOnce() {
        assertEquals(HceRouting.PLACEHOLDER_AID, HceRouting.normalizeAid(HceRouting.PLACEHOLDER_AID))
        val ppse = "325041592E5359532E4444463031"
        assertEquals(listOf(ppse), HceRouting.validAids(listOf("325041592e5359532e4444463031")).getOrThrow())
        assertEquals(
            listOf(ppse, HceRouting.PLACEHOLDER_AID),
            HceRouting.withPlaceholder(listOf(ppse, HceRouting.PLACEHOLDER_AID), HceRouting.PLACEHOLDER_AID),
        )
        assertEquals("linkLoss", HceRouting.deactivationReason(true))
        assertEquals("deselected", HceRouting.deactivationReason(false))
    }

    @Test
    fun serviceXmlHasOnlyThePlaceholderAndNoPaymentCategory() {
        val xml = File("src/main/res/xml/apduservice.xml").readText()
        assertTrue("android:name=\"${HceRouting.PLACEHOLDER_AID}\"" in xml)
        assertFalse("payment" in xml.substringAfter("<aid-group"))
    }

    @Test
    fun paymentCardEmulationIsDeclared() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("DeftPaymentApduService" in manifest)
        assertTrue(File("src/main/res/xml/apduservice_payment.xml").exists())
        val payment = Capability.NFC_HCE_PAYMENT
        assertEquals(payment, Capability.fromId("nfc.hce.payment"))
        assertEquals(payment, BridgeCatalog.capabilityFor("nfc.paymentRegister"))
        assertEquals(Capability.NFC_HCE, BridgeCatalog.capabilityFor("nfc.hceRegister"))
    }
}
