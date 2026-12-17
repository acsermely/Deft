package app.barebone.nfc

import app.barebone.catalog.BridgeCatalog
import app.barebone.catalog.Capability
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
}
