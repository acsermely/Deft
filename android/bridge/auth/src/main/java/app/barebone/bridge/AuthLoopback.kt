package app.barebone.bridge

import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * The one-shot listener behind `auth.prepare {redirect: "loopback"}`: for sign-in providers that
 * refuse a custom-scheme callback (OpenRouter) but accept `http://localhost:<port>/...`.
 *
 * Binds 127.0.0.1 (and ::1 on the same port when the phone has it) only. It answers every request
 * that is not exactly `GET /cb/<nonce>` with 404 and keeps waiting; the matching request gets a small
 * static page, `Connection: close`, and ends the listener. Query values are never written into the page.
 * The pure parts ([matchTarget], [page]) are unit tested; the sockets are DEVICE-UNCHECKED
 * (auth loopback): check an OpenRouter sign-in from the Agent sample end to end.
 */
object AuthLoopback {
    /** Longest request line read; longer ones are not a redirect we would hand to an app anyway. */
    const val MAX_LINE = AuthSpec.MAX_URL + 32
    private const val CLIENT_TIMEOUT_MS = 5_000

    fun redirectUri(port: Int, nonce: String): String = "http://localhost:$port/cb/$nonce"

    /**
     * The request target (`/cb/<nonce>` plus any `?query`) when [requestLine] is a `GET` of exactly
     * that path for [nonce], else null. HEAD, other paths, extra path segments and other nonces are null.
     */
    fun matchTarget(requestLine: String, nonce: String): String? {
        val parts = requestLine.trim().split(' ')
        if (parts.size < 2 || parts[0] != "GET") return null
        val target = parts[1]
        val path = target.substringBefore('?')
        if (path != "/cb/$nonce") return null
        return target
    }

    /** The page shown in the browser; [appName] is escaped and nothing from the request goes in. */
    fun page(appName: String): String =
        "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width\">" +
            "<title>Signed in</title><body style=\"font:18px sans-serif;padding:24px\">" +
            "<p>You can return to ${escape(appName)}.</p></body>"

    fun escape(text: String): String = buildString {
        for (c in text) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(c)
        }
    }

    /** Reads the first line (up to [max] bytes, ends at LF); null when none arrives in time or it is too long. */
    fun readRequestLine(input: InputStream, max: Int = MAX_LINE): String? {
        val out = java.io.ByteArrayOutputStream()
        while (out.size() <= max) {
            val b = input.read()
            if (b < 0) break
            if (b == '\n'.code) return out.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            out.write(b)
        }
        return null
    }

    fun response(status: String, body: String): ByteArray {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        return head.toByteArray(Charsets.US_ASCII) + bytes
    }

    /** Opens the loopback-only sockets on a random port. Throws when none can be bound. */
    fun open(nonce: String, appName: String): Listener {
        val v4 = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val v6 = runCatching { ServerSocket(v4.localPort, 4, InetAddress.getByName("::1")) }.getOrNull()
        return Listener(listOfNotNull(v4, v6), nonce, appName)
    }

    class Listener internal constructor(
        private val sockets: List<ServerSocket>,
        private val nonce: String,
        private val appName: String,
    ) : Closeable {
        val port: Int get() = sockets.first().localPort

        @Volatile private var done = false
        @Volatile private var started = false

        /**
         * Starts accepting. [onHit] gets the request target of the one matching request, once, then
         * the listener closes. Connections queue in the backlog until this is called.
         */
        @Synchronized
        fun serve(onHit: (target: String) -> Unit) {
            if (started || done) return
            started = true
            for (server in sockets) {
                Thread({ acceptLoop(server, onHit) }, "auth-loopback").apply { isDaemon = true }.start()
            }
        }

        private fun acceptLoop(server: ServerSocket, onHit: (String) -> Unit) {
            while (!done) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                // A thread per connection, so a client that sends nothing cannot stall the real redirect.
                Thread({ handle(client, onHit) }, "auth-loopback-conn").apply { isDaemon = true }.start()
            }
        }

        private fun handle(client: Socket, onHit: (String) -> Unit) {
            client.use {
                it.soTimeout = CLIENT_TIMEOUT_MS
                val line = runCatching { readRequestLine(it.getInputStream()) }.getOrNull().orEmpty()
                val target = matchTarget(line, nonce)
                val claimed = target != null && target.length <= AuthSpec.MAX_URL && claim()
                val reply = if (claimed) response("200 OK", page(appName)) else response("404 Not Found", "Not found.")
                runCatching { it.getOutputStream().apply { write(reply); flush() }; it.shutdownOutput() }
                if (claimed) {
                    close()
                    onHit(target!!)
                }
                // Closing with the request's headers unread resets the connection, and the browser loses the page.
                runCatching { drain(it.getInputStream()) }
            }
        }

        private fun drain(input: InputStream) {
            val buffer = ByteArray(4096)
            var left = 64 * 1024
            while (left > 0) {
                val n = input.read(buffer)
                if (n < 0) return
                left -= n
            }
        }

        @Synchronized
        private fun claim(): Boolean {
            if (done) return false
            done = true
            return true
        }

        override fun close() {
            done = true
            sockets.forEach { runCatching { it.close() } }
        }
    }
}
