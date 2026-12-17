package app.barebone.workspace

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicAddressTest {
    private fun ip(vararg b: Int): java.net.InetAddress = java.net.InetAddress.getByAddress(ByteArray(b.size) { b[it].toByte() })

    /** An IPv6 address kept as IPv6 even when it wraps an IPv4 one, as a resolver may return it. */
    private fun v6(vararg b: Int): java.net.InetAddress =
        java.net.Inet6Address.getByAddress(null, ByteArray(16) { b[it].toByte() }, 0)

    @Test
    fun localAddressesAreRefused() {
        for (a in listOf(ip(127, 0, 0, 1), ip(10, 1, 2, 3), ip(192, 168, 0, 1), ip(172, 16, 0, 1), ip(169, 254, 1, 1), ip(0, 0, 0, 0))) {
            assertTrue("$a", PublicAddress.isLocalAddress(a))
        }
        // 100.64.0.0/10 is carrier-grade NAT: 100.64.x.x through 100.127.x.x.
        assertTrue(PublicAddress.isLocalAddress(ip(100, 64, 0, 1)))
        assertTrue(PublicAddress.isLocalAddress(ip(100, 127, 255, 255)))
        assertFalse(PublicAddress.isLocalAddress(ip(100, 63, 255, 255)))
        assertFalse(PublicAddress.isLocalAddress(ip(100, 128, 0, 1)))
        assertFalse(PublicAddress.isLocalAddress(ip(93, 184, 216, 34)))
        assertTrue(PublicAddress.isLocalAddress(v6(0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)))
    }

    @Test
    fun ipv6FormsOfLocalIpv4AreRefused() {
        val mapped = { a: Int, b: Int, c: Int, d: Int -> v6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, a, b, c, d) }
        val compatible = { a: Int, b: Int, c: Int, d: Int -> v6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, a, b, c, d) }
        for (f in listOf(mapped, compatible)) {
            assertTrue(PublicAddress.isLocalAddress(f(127, 0, 0, 1)))
            assertTrue(PublicAddress.isLocalAddress(f(192, 168, 1, 1)))
            assertTrue(PublicAddress.isLocalAddress(f(100, 100, 0, 1)))
            assertFalse(PublicAddress.isLocalAddress(f(93, 184, 216, 34)))
        }
    }

    @Test
    fun moreReservedIpv4RangesAreRefused() {
        for (a in listOf(ip(198, 18, 0, 1), ip(198, 19, 255, 255), ip(0, 1, 2, 3), ip(240, 0, 0, 1), ip(255, 255, 255, 255))) {
            assertTrue("$a", PublicAddress.isLocalAddress(a))
        }
        assertFalse(PublicAddress.isLocalAddress(ip(198, 17, 255, 255)))
        assertFalse(PublicAddress.isLocalAddress(ip(198, 20, 0, 1)))
        assertFalse(PublicAddress.isLocalAddress(ip(223, 255, 255, 255)))
    }

    @Test
    fun nat64AndSixToFourWrappingLocalIpv4AreRefused() {
        val nat64 = { a: Int, b: Int, c: Int, d: Int -> v6(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, a, b, c, d) }
        val sixToFour = { a: Int, b: Int, c: Int, d: Int -> v6(0x20, 0x02, a, b, c, d, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) }
        for (f in listOf(nat64, sixToFour)) {
            assertTrue(PublicAddress.isLocalAddress(f(127, 0, 0, 1)))
            assertTrue(PublicAddress.isLocalAddress(f(10, 0, 0, 1)))
            assertTrue(PublicAddress.isLocalAddress(f(192, 168, 1, 1)))
            assertTrue(PublicAddress.isLocalAddress(f(198, 18, 0, 1)))
            assertFalse(PublicAddress.isLocalAddress(f(93, 184, 216, 34)))
        }
    }

    @Test
    fun peerCheckRefusesTlsOverAConnectionToALocalAddress() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            java.net.Socket(server.inetAddress, server.localPort).use { raw ->
                val factory = PublicAddress.peerCheckingSocketFactory()
                org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                    factory.createSocket(raw, "example.com", 443, true)
                }
                org.junit.Assert.assertTrue(raw.isClosed)
            }
        }
    }
}
