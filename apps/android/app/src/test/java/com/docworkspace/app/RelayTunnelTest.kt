package com.docworkspace.app

import com.docworkspace.app.net.RelayTunnel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * The tunnel is plain sockets, so the JVM tests exercise the real code: a
 * fake relay implementing the documented protocol proves the JOIN handshake
 * and the byte-exact splice, and a dead relay proves the failure shape the
 * route fallback depends on.
 */
class RelayTunnelTest {

    private val fingerprint = "ab".repeat(32)

    /** A minimal in-test relay: one host listener waiting, joins paired to it. */
    private class FakeRelay {
        val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        @Volatile var joinLines = mutableListOf<String>()
        @Volatile var hostLines = mutableListOf<String>()

        fun start() {
            Thread {
                val sockets = mutableListOf<Socket>()
                while (!server.isClosed) {
                    val conn = try { server.accept() } catch (_: Exception) { break }
                    sockets += conn
                    Thread { handle(conn) }.start()
                }
            }.start()
        }

        private fun readLine(input: InputStream): String {
            val line = StringBuilder()
            while (line.length < 128) {
                val b = input.read()
                if (b < 0 || b == '\n'.code) break
                line.append(b.toChar())
            }
            return line.toString()
        }

        private fun handle(conn: Socket) {
            val line = readLine(conn.getInputStream())
            when {
                line.startsWith("HOST ") -> {
                    synchronized(hostLines) { hostLines.add(line) }
                    // This test never pairs a host listener; the join path is
                    // what matters here. Idle means doing nothing at all.
                }
                line.startsWith("JOIN ") -> {
                    synchronized(joinLines) { joinLines.add(line) }
                    conn.getOutputStream().write("PAIRED\n".toByteArray())
                    conn.getOutputStream().flush()
                    // Behave as an echoing tunnel endpoint: whatever the phone
                    // sends through the splice comes straight back.
                    val input = conn.getInputStream()
                    val buffer = ByteArray(4096)
                    try {
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            conn.getOutputStream().write(buffer, 0, n)
                            conn.getOutputStream().flush()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    @Test
    fun `loopback url appears once the tunnel starts`() {
        val relay = FakeRelay().also { it.start() }
        val tunnel = RelayTunnel.shared("127.0.0.1:${relay.server.localPort}", fingerprint)
        assertNotNull(tunnel)
        assertNotNull(tunnel!!.loopbackUrl)
        assertTrue(tunnel.loopbackUrl!!.startsWith("https://127.0.0.1:"))
    }

    @Test
    fun `join handshake carries the bare fingerprint and bytes echo through the splice`() {
        val relay = FakeRelay().also { it.start() }
        val tunnel = RelayTunnel.shared("127.0.0.1:${relay.server.localPort}", fingerprint)!!
        val port = tunnel.loopbackUrl!!.removePrefix("https://127.0.0.1:").toInt()

        val client = Socket(InetAddress.getLoopbackAddress(), port)
        client.soTimeout = 5_000
        // The client speaks TLS in production; any bytes prove the splice here.
        val probe = byteArrayOf(22, 3, 1, 0, 99, 1, 2, 3)
        client.getOutputStream().write(probe)
        client.getOutputStream().flush()
        val echoed = ByteArray(probe.size)
        var read = 0
        while (read < echoed.size) {
            val n = client.getInputStream().read(echoed, read, echoed.size - read)
            if (n < 0) break
            read += n
        }
        assertTrue(probe.contentEquals(echoed))

        // The relay saw the join for exactly the pinned host identity.
        val deadline = System.currentTimeMillis() + 2_000
        while (relay.joinLines.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertEquals(listOf("JOIN $fingerprint"), relay.joinLines)
        client.close()
    }

    @Test
    fun `a dead relay kills the loopback connection like any dead route`() {
        // Nothing listens on this port; the tunnel accept loop must still serve,
        // and the connection must simply die — the exact shape of a route miss.
        val tunnel = RelayTunnel.shared("127.0.0.1:9", fingerprint)!!
        val port = tunnel.loopbackUrl!!.removePrefix("https://127.0.0.1:").toInt()
        val client = Socket(InetAddress.getLoopbackAddress(), port)
        client.soTimeout = 4_000
        val outcome = runCatching {
            client.getOutputStream().write(byteArrayOf(1, 2, 3))
            client.getOutputStream().flush()
            client.getInputStream().read()
        }
        client.close()
        // Either an exception or a clean end-of-stream: never a hanging socket.
        assertTrue(outcome.isFailure || outcome.getOrNull() == -1)
    }

    @Test
    fun `malformed relay addresses never produce a tunnel`() {
        assertNull(RelayTunnel.shared("no-port", fingerprint))
        assertNull(RelayTunnel.shared("127.0.0.1:notaport", fingerprint))
        assertNull(RelayTunnel.shared("127.0.0.1:99999", fingerprint))
        assertNull(RelayTunnel.shared("127.0.0.1:7900", "tooshort"))
    }
}
