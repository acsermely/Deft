package app.barebone.ui.settings

import app.barebone.ui.settings.SettingsPathHandler.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Settings origin serves, and what it refuses. */
class SettingsPathHandlerTest {
    private fun resolve(path: String) = SettingsPathHandler.resolve(path)

    @Test
    fun rootAndIndexServeTheIndexPage() {
        assertEquals(Target.Asset("index.html"), resolve("/"))
        assertEquals(Target.Asset("index.html"), resolve(""))
        assertEquals(Target.Asset("index.html"), resolve("/index.html"))
        assertEquals(Target.Asset("settings.js"), resolve("/settings.js"))
        assertEquals(Target.Asset("modules/router.js"), resolve("/modules/router.js"))
    }

    @Test
    fun parentSegmentsAreRefused() {
        for (path in listOf(
            "/../secret", "/..", "/a/../index.html", "/modules/../../x", "/_barebone/v1/../x",
            "/%2e%2e/x", "/modules/%2e%2e/x", "/..%2fx", "/a\\b",
        )) {
            assertEquals(path, Target.NotFound, resolve(path))
        }
    }

    @Test
    fun deeperThanOneFolderIsRefused() {
        assertEquals(Target.NotFound, resolve("/a/b/c.js"))
        assertEquals(Target.NotFound, resolve("/modules/"))
        assertEquals(Target.NotFound, resolve("//x.js"))
        assertEquals(Target.NotFound, resolve("/.hidden"))
    }

    @Test
    fun unknownBareboneRuntimePathsAreRefused() {
        assertEquals(Target.NotFound, resolve("/_barebone/"))
        assertEquals(Target.NotFound, resolve("/_barebone/v2/base.css"))
        assertEquals(Target.NotFound, resolve("/_barebone/v1/picked/token"))
        assertEquals(Target.NotFound, resolve("/_barebone/v1/background.html/x"))
        assertEquals(Target.NotFound, resolve("/_barebone/other"))
        assertEquals(Target.NotFound, resolve("/_barebone/v1/"))
    }

    @Test
    fun theRuntimeAndThemeAreServed() {
        assertEquals(Target.Theme, resolve("/_barebone/v1/theme.css"))
        assertEquals(Target.Theme, resolve("/_barebone/v1/theme.css?v=3"))
        assertEquals(Target.Runtime("base.css"), resolve("/_barebone/v1/base.css"))
        assertEquals(Target.Runtime("fonts/geist.woff2"), resolve("/_barebone/v1/fonts/geist.woff2"))
    }

    @Test
    fun cspAllowsNoNetwork() {
        val csp = SettingsPathHandler.CSP
        assertTrue(csp.contains("connect-src 'none'"))
        assertTrue(csp.contains("frame-src 'none'"))
        assertTrue(csp.contains("script-src 'self'"))
        assertFalse(csp.contains("https:"))
        assertFalse(csp.contains("unsafe"))
        assertEquals("https://settings.barebone.internal", SettingsPathHandler.ORIGIN)
    }
}
