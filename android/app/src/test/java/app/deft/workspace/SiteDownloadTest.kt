package app.deft.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class SiteDownloadTest {
    @Test
    fun defaultPortIsDroppedFromOrigin() {
        assertEquals("https://x.example", SiteDownload.originOf(URI("https://x.example:443/a/")))
        assertEquals("http://x.example", SiteDownload.originOf(URI("http://x.example:80/a/")))
    }

    @Test
    fun otherPortsAreKept() {
        assertEquals("https://x.example:8443", SiteDownload.originOf(URI("https://x.example:8443/")))
        assertEquals("http://x.example:443", SiteDownload.originOf(URI("http://x.example:443/")))
    }

    @Test
    fun schemeAndHostAreLowercased() {
        assertEquals("https://x.example", SiteDownload.originOf(URI("HTTPS://X.Example/")))
    }

    @Test
    fun normalizedBaseIgnoresDefaultPortAndCase() {
        assertEquals("https://x.example/a/", SiteDownload.normalizedBase(URI("https://x.example:443/a/")))
        assertEquals(
            SiteDownload.normalizedBase(URI("https://x.example/a/")),
            SiteDownload.normalizedBase(URI("https://X.EXAMPLE:443/a/")),
        )
    }

    @Test
    fun normalizedBaseDropsFileQueryAndFragment() {
        assertEquals("https://x.example/a/", SiteDownload.normalizedBase(URI("https://x.example/a/index.html?q=1#f")))
        assertEquals("https://x.example/a/", SiteDownload.normalizedBase(URI("https://x.example/a")))
    }

    @Test
    fun sameHostDifferentFolderIsDifferentSite() {
        assertNotEquals(
            SiteDownload.normalizedBase(URI("https://deft.example/apps/a/")),
            SiteDownload.normalizedBase(URI("https://deft.example/apps/b/")),
        )
    }

    @Test
    fun dotSegmentsDoNotMakeAnotherSite() {
        assertEquals("https://x.example/b/", SiteDownload.normalizedBase(URI("https://x.example/a/../b/")))
        assertEquals(
            SiteDownload.normalizedBase(URI("https://x.example/b/")),
            SiteDownload.normalizedBase(URI("https://x.example/a/./../b")),
        )
    }

    @Test
    fun redirectsMustStayUnderTheSiteFolder() {
        val site = "https://x.example/apps/notes/"
        assertTrue(SiteDownload.isWithinSite(URI("https://x.example/apps/notes/app.js"), site))
        assertTrue(SiteDownload.isWithinSite(URI("https://X.example:443/apps/notes/img/a.png"), site))
        assertFalse(SiteDownload.isWithinSite(URI("https://x.example/apps/other/app.js"), site))
        assertFalse(SiteDownload.isWithinSite(URI("https://x.example/apps/notes-evil/app.js"), site))
        assertFalse(SiteDownload.isWithinSite(URI("https://x.example/apps/notes/../other/app.js"), site))
        assertFalse(SiteDownload.isWithinSite(URI("https://y.example/apps/notes/app.js"), site))
    }

    private fun ip(vararg b: Int): java.net.InetAddress = java.net.InetAddress.getByAddress(ByteArray(b.size) { b[it].toByte() })

    /** An IPv6 address kept as IPv6 even when it wraps an IPv4 one, as a resolver may return it. */
    private fun v6(vararg b: Int): java.net.InetAddress =
        java.net.Inet6Address.getByAddress(null, ByteArray(16) { b[it].toByte() }, 0)

    @Test
    fun localAddressesAreRefused() {
        for (a in listOf(ip(127, 0, 0, 1), ip(10, 1, 2, 3), ip(192, 168, 0, 1), ip(172, 16, 0, 1), ip(169, 254, 1, 1), ip(0, 0, 0, 0))) {
            assertTrue("$a", SiteDownload.isLocalAddress(a))
        }
        // 100.64.0.0/10 is carrier-grade NAT: 100.64.x.x through 100.127.x.x.
        assertTrue(SiteDownload.isLocalAddress(ip(100, 64, 0, 1)))
        assertTrue(SiteDownload.isLocalAddress(ip(100, 127, 255, 255)))
        assertFalse(SiteDownload.isLocalAddress(ip(100, 63, 255, 255)))
        assertFalse(SiteDownload.isLocalAddress(ip(100, 128, 0, 1)))
        assertFalse(SiteDownload.isLocalAddress(ip(93, 184, 216, 34)))
        assertTrue(SiteDownload.isLocalAddress(v6(0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)))
    }

    @Test
    fun ipv6FormsOfLocalIpv4AreRefused() {
        val mapped = { a: Int, b: Int, c: Int, d: Int -> v6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, a, b, c, d) }
        val compatible = { a: Int, b: Int, c: Int, d: Int -> v6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, a, b, c, d) }
        for (f in listOf(mapped, compatible)) {
            assertTrue(SiteDownload.isLocalAddress(f(127, 0, 0, 1)))
            assertTrue(SiteDownload.isLocalAddress(f(192, 168, 1, 1)))
            assertTrue(SiteDownload.isLocalAddress(f(100, 100, 0, 1)))
            assertFalse(SiteDownload.isLocalAddress(f(93, 184, 216, 34)))
        }
    }

    @Test
    fun moreReservedIpv4RangesAreRefused() {
        for (a in listOf(ip(198, 18, 0, 1), ip(198, 19, 255, 255), ip(0, 1, 2, 3), ip(240, 0, 0, 1), ip(255, 255, 255, 255))) {
            assertTrue("$a", SiteDownload.isLocalAddress(a))
        }
        assertFalse(SiteDownload.isLocalAddress(ip(198, 17, 255, 255)))
        assertFalse(SiteDownload.isLocalAddress(ip(198, 20, 0, 1)))
        assertFalse(SiteDownload.isLocalAddress(ip(223, 255, 255, 255)))
    }

    @Test
    fun nat64AndSixToFourWrappingLocalIpv4AreRefused() {
        val nat64 = { a: Int, b: Int, c: Int, d: Int -> v6(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, a, b, c, d) }
        val sixToFour = { a: Int, b: Int, c: Int, d: Int -> v6(0x20, 0x02, a, b, c, d, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) }
        for (f in listOf(nat64, sixToFour)) {
            assertTrue(SiteDownload.isLocalAddress(f(127, 0, 0, 1)))
            assertTrue(SiteDownload.isLocalAddress(f(10, 0, 0, 1)))
            assertTrue(SiteDownload.isLocalAddress(f(192, 168, 1, 1)))
            assertTrue(SiteDownload.isLocalAddress(f(198, 18, 0, 1)))
            assertFalse(SiteDownload.isLocalAddress(f(93, 184, 216, 34)))
        }
    }
}
