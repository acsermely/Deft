package app.barebone.bluetooth

import android.bluetooth.BluetoothGattCharacteristic as C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleNamesTest {
    @Test
    fun cccdModes() {
        assertEquals("notify", BleCccd.mode(byteArrayOf(1, 0)))
        assertEquals("indicate", BleCccd.mode(byteArrayOf(2, 0)))
        assertNull(BleCccd.mode(byteArrayOf(0, 0)))
        assertNull(BleCccd.mode(null))
        assertNull(BleCccd.mode(ByteArray(0)))
    }

    @Test
    fun writeWithoutResponseIsAnAlias() {
        assertEquals(
            BleGattNames.properties(listOf("read", "writeNoResponse", "notify")),
            BleGattNames.properties(listOf("read", "writeWithoutResponse", "notify")),
        )
        assertTrue(BleGattNames.properties(listOf("writeWithoutResponse")) and C.PROPERTY_WRITE_NO_RESPONSE != 0)
        assertNull(BleGattNames.unknown(listOf("read", "write", "writeWithoutResponse", "notify"), listOf("read", "write")))
    }

    @Test
    fun unknownNamesAreErrorsNotDropped() {
        assertTrue(BleGattNames.unknown(listOf("read", "notifiy"), emptyList())!!.contains("notifiy"))
        assertTrue(BleGattNames.unknown(emptyList(), listOf("readwrite"))!!.contains("readwrite"))
    }

    @Test
    fun defaultsWhenEmpty() {
        assertEquals(C.PROPERTY_READ or C.PROPERTY_WRITE or C.PROPERTY_NOTIFY, BleGattNames.properties(emptyList()))
        assertEquals(C.PERMISSION_READ or C.PERMISSION_WRITE, BleGattNames.permissions(emptyList()))
    }
}
