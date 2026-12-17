package app.barebone.webview

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Https frames are left to the CSP; top-level rules are unchanged. */
class BareboneNavigationTest {
    @Test
    fun subframeHttpsPasses() {
        assertTrue(BareboneNavigation.allowSubframe("https://js.stripe.com/v3/three-ds", isForMainFrame = false))
        assertTrue(BareboneNavigation.allowSubframe("https://acs.bank.example/challenge", isForMainFrame = false))
    }

    @Test
    fun mainFrameNeverPasses() {
        assertFalse(BareboneNavigation.allowSubframe("https://js.stripe.com/", isForMainFrame = true))
    }

    @Test
    fun otherSchemesInFramesStillGoThroughDecide() {
        for (url in listOf("http://js.stripe.com/", "intent://x#Intent;end", "javascript:alert(1)", "tel:123", "file:///etc/hosts")) {
            assertFalse(url, BareboneNavigation.allowSubframe(url, isForMainFrame = false))
        }
    }
}
