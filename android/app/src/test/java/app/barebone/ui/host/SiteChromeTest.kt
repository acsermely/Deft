package app.barebone.ui.host

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteChromeTest {
    @Test
    fun lightSitesGetDarkIcons() {
        assertTrue(SiteChrome.lightBars(1f))
        assertTrue(SiteChrome.lightBars(0.5f))
        assertFalse(SiteChrome.lightBars(0f))
        assertFalse(SiteChrome.lightBars(0.05f))
    }
}
