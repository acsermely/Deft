package app.deft.webview

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Https frames are left to the CSP; top-level rules are unchanged. */
class DeftNavigationTest {
    @Test
    fun subframeHttpsPasses() {
        assertTrue(DeftNavigation.allowSubframe("https://js.stripe.com/v3/three-ds", isForMainFrame = false))
        assertTrue(DeftNavigation.allowSubframe("https://acs.bank.example/challenge", isForMainFrame = false))
    }

    @Test
    fun mainFrameNeverPasses() {
        assertFalse(DeftNavigation.allowSubframe("https://js.stripe.com/", isForMainFrame = true))
    }

    @Test
    fun otherSchemesInFramesStillGoThroughDecide() {
        for (url in listOf("http://js.stripe.com/", "intent://x#Intent;end", "javascript:alert(1)", "tel:123", "file:///etc/hosts")) {
            assertFalse(url, DeftNavigation.allowSubframe(url, isForMainFrame = false))
        }
    }
}
