package app.barebone.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class VerifyProfileTest {
    @Test
    fun verificationsNeverUseTheAppsOwnProfile() {
        assertEquals("verify_clock", AppVerifier.verifyProfile("clock"))
        val own = BareboneWebViewConfig.profileName(null, "https://clock.app.barebone.internal")
        assertNotEquals(own, AppVerifier.verifyProfile("clock"))
    }
}
