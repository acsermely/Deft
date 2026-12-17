package app.barebone.workspace

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet6Address
import java.net.InetAddress

/** Checks that keep a website install (its pages, manifest and icon) off the LAN and the phone itself. */
object PublicAddress {
    /** Reads [input] to the end, or returns null as soon as it passes [limit] bytes. */
    fun readBounded(input: InputStream, limit: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray()
            total += n
            if (total > limit) return null
            out.write(buf, 0, n)
        }
    }

    /**
     * A public name can still resolve to the LAN or the phone itself (`127.0.0.1.nip.io`), so the
     * resolved addresses are checked too. The connection resolves again, so a fast DNS rebind could
     * slip past this check alone; [peerCheckingSocketFactory] checks the address actually connected to.
     */
    fun requirePublicAddress(host: String, allowLocalHttp: Boolean) {
        if (allowLocalHttp && host.lowercase() in setOf("localhost", "127.0.0.1", "10.0.2.2")) return
        val addresses = try {
            InetAddress.getAllByName(host)
        } catch (e: java.net.UnknownHostException) {
            throw IllegalArgumentException("can't find $host")
        }
        for (a in addresses) {
            if (isLocalAddress(a)) throw IllegalArgumentException("$host points at a local address")
        }
    }

    /**
     * An [javax.net.ssl.SSLSocketFactory] that refuses to start TLS over a TCP connection whose peer is a local address
     * ([isLocalAddress]). HttpsURLConnection layers TLS over the socket it already connected, so this sees the address
     * the request really goes to, after every DNS lookup, before a byte is sent (no DNS rebinding window).
     */
    fun peerCheckingSocketFactory(
        base: javax.net.ssl.SSLSocketFactory = javax.net.ssl.HttpsURLConnection.getDefaultSSLSocketFactory(),
    ): javax.net.ssl.SSLSocketFactory = object : javax.net.ssl.SSLSocketFactory() {
        private fun check(socket: java.net.Socket) {
            val peer = socket.inetAddress ?: throw java.io.IOException("not connected")
            if (isLocalAddress(peer)) {
                runCatching { socket.close() }
                throw java.io.IOException("connection reached a local address")
            }
        }
        override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites
        override fun createSocket(s: java.net.Socket, host: String?, port: Int, autoClose: Boolean): java.net.Socket {
            check(s)
            return base.createSocket(s, host, port, autoClose)
        }
        // Unlayered sockets are not used by HttpsURLConnection; each one is checked once connected.
        override fun createSocket(host: String?, port: Int): java.net.Socket = base.createSocket(host, port).also(::check)
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): java.net.Socket =
            base.createSocket(host, port, localHost, localPort).also(::check)
        override fun createSocket(host: InetAddress?, port: Int): java.net.Socket = base.createSocket(host, port).also(::check)
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): java.net.Socket =
            base.createSocket(address, port, localAddress, localPort).also(::check)
    }

    /**
     * Loopback, LAN, link-local, unspecified, multicast, IPv6 unique-local, carrier-grade NAT
     * (100.64.0.0/10), benchmarking (198.18.0.0/15), "this network" (0.0.0.0/8) and reserved
     * (240.0.0.0/4) addresses. An IPv6 address that wraps an IPv4 one (`::ffff:a.b.c.d` mapped,
     * `::a.b.c.d` compatible, `64:ff9b::a.b.c.d` NAT64, `2002:aabb:ccdd::` 6to4) is judged by the
     * IPv4 address inside.
     */
    fun isLocalAddress(a: InetAddress): Boolean {
        val raw = a.address
        if (a is Inet6Address && raw.size == 16) {
            fun b(i: Int) = raw[i].toInt() and 0xff
            val prefixZero = (0 until 10).all { b(it) == 0 }
            val mapped = prefixZero && b(10) == 0xff && b(11) == 0xff
            val compatible = prefixZero && b(10) == 0 && b(11) == 0
            val nat64 = b(0) == 0x00 && b(1) == 0x64 && b(2) == 0xff && b(3) == 0x9b && (4 until 12).all { b(it) == 0 }
            val sixToFour = b(0) == 0x20 && b(1) == 0x02
            val inner = when {
                mapped || compatible || nat64 -> raw.copyOfRange(12, 16)
                sixToFour -> raw.copyOfRange(2, 6)
                else -> null
            }
            if (inner != null) return isLocalAddress(InetAddress.getByAddress(inner))
        }
        val uniqueLocal = a is Inet6Address && (raw[0].toInt() and 0xfe) == 0xfc
        val v4 = raw.size == 4
        val first = raw[0].toInt() and 0xff
        val carrierGradeNat = v4 && first == 100 && (raw[1].toInt() and 0xc0) == 0x40
        val benchmarking = v4 && first == 198 && (raw[1].toInt() and 0xfe) == 18
        val thisNetwork = v4 && first == 0
        val reserved = v4 && first >= 240
        return a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
            a.isAnyLocalAddress || a.isMulticastAddress || uniqueLocal || carrierGradeNat ||
            benchmarking || thisNetwork || reserved
    }
}
