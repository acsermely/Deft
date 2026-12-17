package app.barebone.registry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebScopeTest {
    @Test
    fun originIsLowercasedWithoutDefaultPort() {
        assertEquals("https://example.com", WebScope.origin("HTTPS://Example.COM:443/a?b#c"))
        assertEquals("https://example.com:8443", WebScope.origin("https://example.com:8443/"))
        assertNull(WebScope.origin("mailto:x@example.com"))
        assertNull(WebScope.origin("file:///etc/hosts"))
    }

    @Test
    fun scopeIsAPathPrefixOnTheSameOrigin() {
        val scope = "https://example.com/app/"
        assertTrue(WebScope.inScope("https://example.com/app/", scope))
        assertTrue(WebScope.inScope("https://example.com/app/x/y?q=1#f", scope))
        assertFalse(WebScope.inScope("https://example.com/application", scope))
        assertFalse(WebScope.inScope("https://example.com/", scope))
        assertFalse(WebScope.inScope("http://example.com/app/", scope))
        assertFalse(WebScope.inScope("https://evil.example.com/app/", scope))
        assertTrue(WebScope.inScope("https://EXAMPLE.com/app/x", scope))
    }

    @Test
    fun originScopeCoversTheWholeSite() {
        assertTrue(WebScope.inScope("https://example.com", "https://example.com/"))
        assertTrue(WebScope.inScope("https://example.com/any/page", "https://example.com/"))
    }

    @Test
    fun defaultScopeIsTheStartUrlsFolder() {
        assertEquals("https://example.com/app/", WebScope.defaultScope("https://example.com/app/start.html?x=1"))
        assertEquals("https://example.com/", WebScope.defaultScope("https://example.com"))
    }

    @Test
    fun resolvesRelativeReferences() {
        assertEquals("https://example.com/a/b.png", WebScope.resolve("https://example.com/a/m.json", "b.png"))
        assertEquals("https://example.com/b.png", WebScope.resolve("https://example.com", "b.png"))
        assertEquals("https://cdn.example/x.png", WebScope.resolve("https://example.com/", "https://cdn.example/x.png"))
    }
}
