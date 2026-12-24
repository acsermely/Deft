package app.barebone.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    private val sha = "a".repeat(64)

    private fun info(code: Any = 9, version: String = "0.3.7", sha256: String = sha) =
        AppUpdate.parse("""{"versionCode":$code,"version":"$version","sha256":"$sha256","later":true}""")

    @Test
    fun readsWhatPublishApkWrites() {
        assertEquals(AppUpdate.Info(9, "0.3.7", sha), info())
    }

    @Test
    fun refusesWhatItCannotUse() {
        assertNull(AppUpdate.parse("<html>not found</html>"))
        assertNull(AppUpdate.parse("{}"))
        assertNull(info(code = 0))
        assertNull(info(code = "\"new\""))
        // The version goes into the download address and onto the screen.
        assertNull(info(version = "0.3.7&x=1"))
        assertNull(info(version = ""))
        assertNull(info(sha256 = "abc"))
        assertNotNull(info(version = "1"))
    }

    @Test
    fun onlyAHigherVersionCodeIsNewer() {
        assertTrue(AppUpdate.isNewer(info()!!, installed = 8))
        assertFalse(AppUpdate.isNewer(info()!!, installed = 9))
        assertFalse(AppUpdate.isNewer(info()!!, installed = 10))
    }

    @Test
    fun checksumIsLowercaseHex() {
        assertEquals("00ff0a", AppUpdate.hex(byteArrayOf(0, -1, 10)))
    }
}
