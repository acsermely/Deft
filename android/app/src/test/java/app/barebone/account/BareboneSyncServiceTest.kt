package app.barebone.account

import android.os.Process
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BareboneSyncServiceTest {
    @Test
    fun onlyTheSystemMayDriveTheSyncAdapter() {
        assertTrue(BareboneSyncService.allowedCaller(Process.SYSTEM_UID))
        assertFalse(BareboneSyncService.allowedCaller(10_123))
        assertFalse(BareboneSyncService.allowedCaller(0))
    }
}
