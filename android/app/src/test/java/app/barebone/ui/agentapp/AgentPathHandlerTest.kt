package app.barebone.ui.agentapp

import app.barebone.ui.settings.SettingsPathHandler.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Barebone agent origin serves, and what it refuses. */
class AgentPathHandlerTest {
    private fun resolve(path: String) = AgentPathHandler.resolve(path)

    @Test
    fun rootAndPageFilesAreServed() {
        assertEquals(Target.Asset("index.html"), resolve("/"))
        assertEquals(Target.Asset("index.html"), resolve("/index.html"))
        assertEquals(Target.Asset("agent.js"), resolve("/agent.js"))
        assertEquals(Target.Asset("modules/markdown.js"), resolve("/modules/markdown.js"))
    }

    @Test
    fun traversalAndDeepPathsAreRefused() {
        for (path in listOf("/../x", "/..", "/a/../index.html", "/%2e%2e/x", "/a\\b", "/a/b/c.js", "//x.js", "/.hidden", "/modules/")) {
            assertEquals(path, Target.NotFound, resolve(path))
        }
    }

    @Test
    fun theRuntimeAndThemeAreServedAndTheRestOfBareboneIsReserved() {
        assertEquals(Target.Theme, resolve("/_barebone/v1/theme.css"))
        assertEquals(Target.Runtime("base.css"), resolve("/_barebone/v1/base.css"))
        assertEquals(Target.Runtime("fonts/geist.woff2"), resolve("/_barebone/v1/fonts/geist.woff2"))
        assertEquals(Target.NotFound, resolve("/_barebone/v1/picked/token"))
        assertEquals(Target.NotFound, resolve("/_barebone/v2/base.css"))
        assertEquals(Target.NotFound, resolve("/_barebone/other"))
    }

    @Test
    fun cspAllowsNoNetworkAndOnlyLocalImages() {
        val csp = AgentPathHandler.CSP
        assertTrue(csp.contains("connect-src 'none'"))
        assertTrue(csp.contains("frame-src 'none'"))
        assertTrue(csp.contains("script-src 'self'"))
        assertTrue(csp.contains("img-src 'self' data: blob:"))
        assertFalse(csp.contains("https:"))
        assertFalse(csp.contains("unsafe"))
        assertEquals("https://agent.barebone.internal", AgentPathHandler.ORIGIN)
        assertEquals(csp, AgentPathHandler.headers("no-store")["Content-Security-Policy"])
        assertEquals("nosniff", AgentPathHandler.headers("no-store")["X-Content-Type-Options"])
    }

    @Test
    fun theOriginIsNotUnderTheAppOriginsNorSettings() {
        assertFalse(AgentPathHandler.HOST.endsWith(".app.barebone.internal"))
        assertFalse(AgentPathHandler.HOST == "settings.barebone.internal")
    }

    @Test
    fun onlyAStrictThumbnailTokenPathIsRoutedToTheCache() {
        val token = "0123456789abcdef-42"
        assertEquals(token, AgentPathHandler.thumbToken("thumb/$token"))
        assertEquals(token, AgentPathHandler.thumbToken("/thumb/$token"))
        for (path in listOf("thumb/", "thumb/x", "thumb/../index.html", "thumb/$token/x", "thumb/$token.jpg", "thumb/0123456789ABCDEF-42", "x/thumb/$token", "thumb/$token?x")) {
            assertEquals(path, null, AgentPathHandler.thumbToken(path))
        }
        // Not a page file either: the Settings rules would serve "thumb/<x>" as an asset, so the thumb route must win.
        assertFalse(AgentPathHandler.CSP.contains("img-src *"))
    }
}
