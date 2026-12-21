package app.barebone.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AuthLoopbackTest {
    private val nonce = "0123456789abcdef0123456789abcdef"

    @Test
    fun matchesExactNoncePathWithQuery() {
        assertEquals("/cb/$nonce?code=x&state=y", AuthLoopback.matchTarget("GET /cb/$nonce?code=x&state=y HTTP/1.1", nonce))
        assertEquals("/cb/$nonce", AuthLoopback.matchTarget("GET /cb/$nonce HTTP/1.1\r", nonce))
    }

    @Test
    fun ignoresEverythingElse() {
        assertNull(AuthLoopback.matchTarget("GET /favicon.ico HTTP/1.1", nonce))
        assertNull(AuthLoopback.matchTarget("GET / HTTP/1.1", nonce))
        assertNull(AuthLoopback.matchTarget("GET /cb/${nonce.reversed()} HTTP/1.1", nonce))
        assertNull(AuthLoopback.matchTarget("GET /cb/$nonce/extra HTTP/1.1", nonce))
        assertNull(AuthLoopback.matchTarget("GET /cb/${nonce}x HTTP/1.1", nonce))
        assertNull(AuthLoopback.matchTarget("POST /cb/$nonce HTTP/1.1", nonce))
        assertNull(AuthLoopback.matchTarget("HEAD /cb/$nonce HTTP/1.1", nonce))
        assertNull(AuthLoopback.matchTarget("", nonce))
        assertNull(AuthLoopback.matchTarget("GET", nonce))
    }

    @Test
    fun redirectUriUsesLocalhostAndNoncePath() {
        assertEquals("http://localhost:4242/cb/$nonce", AuthLoopback.redirectUri(4242, nonce))
        assertEquals(nonce, AuthSpec.nonceFromPath("/cb/$nonce"))
    }

    @Test
    fun pageEscapesAppNameAndNeverCarriesQuery() {
        val html = AuthLoopback.page("<script>x</script> & \"q\"")
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(html.contains("You can return to"))
    }

    @Test
    fun readsBoundedRequestLine() {
        assertEquals("GET / HTTP/1.1", AuthLoopback.readRequestLine(ByteArrayInputStream("GET / HTTP/1.1\r\nHost: x\r\n".toByteArray())))
        assertNull(AuthLoopback.readRequestLine(ByteArrayInputStream(ByteArray(100) { 'a'.code.toByte() }), max = 10))
    }

    private fun get(port: Int, path: String): String =
        Socket(InetAddress.getByName("127.0.0.1"), port).use {
            it.soTimeout = 5_000
            it.getOutputStream().write("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
            it.getInputStream().readBytes().toString(Charsets.UTF_8)
        }

    @Test
    fun listenerAnswers404ThenCompletesOnceOnMatch() {
        val listener = AuthLoopback.open(nonce, "Demo")
        val hits = mutableListOf<String>()
        val latch = CountDownLatch(1)
        listener.serve { hits += it; latch.countDown() }
        assertTrue(get(listener.port, "/favicon.ico").startsWith("HTTP/1.1 404"))
        val ok = get(listener.port, "/cb/$nonce?code=abc")
        assertTrue(ok.startsWith("HTTP/1.1 200"))
        assertTrue(ok.contains("Connection: close"))
        assertFalse(ok.contains("abc"))
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("/cb/$nonce?code=abc"), hits)
        // Closed after the match.
        assertTrue(runCatching { get(listener.port, "/cb/$nonce?code=again") }.isFailure)
        assertEquals(1, hits.size)
    }
}
