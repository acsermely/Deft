package app.barebone.bluetooth

import android.Manifest
import app.barebone.bridge.modules.BluetoothModule
import org.junit.Assert.assertEquals
import org.junit.Test

class ScanPermissionsTest {
    /** Without precise location Android drops every scan result and reports no error. */
    @Test
    fun aScanAsksForPreciseLocationOnEveryVersion() {
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), BluetoothModule.scanPermissions(30))
        assertEquals(
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            BluetoothModule.scanPermissions(31),
        )
    }
}
