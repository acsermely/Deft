package app.barebone.sms

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class MmsPduTest {
    private fun bytes(hex: String) = hex.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    /** A length that reads as negative used to move the reader back, forever. */
    @Test(timeout = 5_000)
    fun aNegativeLengthDoesNotLoop() {
        MmsPdu.parseNotification(bytes("8C 82 85 1F 8F FF FF FF 79"))
        MmsPdu.parseRetrieve(bytes("8C 84 85 1F 8F FF FF FF 79"))
    }

    @Test
    fun aSenderLongerThanTheMessageIsRead() {
        assertNotNull(MmsPdu.parseRetrieve(bytes("8C 84 89 1E 80 31 32 33 00 84 A3 01")))
    }

    @Test(timeout = 30_000)
    fun randomMessagesNeverThrowOrHang() {
        val random = java.util.Random(7)
        repeat(100_000) {
            val raw = ByteArray(1 + random.nextInt(40)).also(random::nextBytes)
            raw[0] = 0x8C.toByte()
            MmsPdu.parseNotification(raw)
            MmsPdu.parseRetrieve(raw)
        }
    }

    @Test
    fun aNotificationIsRead() {
        val raw = bytes("8C 82 98 74 00 8D 90 89 06 80") + "+361".toByteArray() + bytes("00 83") + "http://x/1".toByteArray() + bytes("00")
        assertEquals(MmsNotification("+361", "", "http://x/1"), MmsPdu.parseNotification(raw))
    }

    @Test
    fun whatIsSentCanBeReadBack() {
        val picture = ByteArray(300) { it.toByte() }
        val parts = MmsPdu.parseRetrieve(MmsPdu.encodeSendReq("+361", "hello", "image/png", picture))!!.parts
        assertEquals(listOf("text/plain", "image/png"), parts.map { it.mime })
        assertEquals("hello", parts[0].text)
        assertArrayEquals(picture, parts[1].bytes)
    }
}
