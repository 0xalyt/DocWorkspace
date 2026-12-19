package com.docworkspace.app.net

import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The phone's end of the untrusted relay route (decision A-93).
 *
 * A tiny loopback proxy: it listens on 127.0.0.1 and, for each connection the
 * pinned HTTP client makes, opens a fresh JOIN through the relay and splices
 * the two sockets byte-for-byte. The pinned TLS session therefore runs
 * end-to-end through the tunnel exactly as it does on the LAN — this class
 * never sees plaintext, terminates nothing, and authenticates nothing.
 *
 * Failure shape is deliberate: when the relay is unreachable or refuses the
 * join, the loopback connection simply dies, which is precisely what every
 * other dead route looks like to the client. Fallback logic needs nothing new.
 */
class RelayTunnel private constructor(
    private val relayHost: String,
    private val relayPort: Int,
    private val hostFingerprintHex: String,
) {
    private val running = AtomicBoolean(true)
    private var server: ServerSocket? = null

    @Volatile
    var loopbackPort: Int = -1
        private set

    val loopbackUrl: String?
        get() = if (loopbackPort > 0) "https://127.0.0.1:$loopbackPort" else null

    /** Starts the accept loop on a daemon thread. Safe to call once. */
    fun start() {
        // Explicit IPv4 loopback: InetAddress.getLoopbackAddress() may resolve
        // to ::1 on Android, and a client dialling 127.0.0.1 then never meets
        // the accept loop — the tunnel silently dead while looking configured.
        val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = socket
        loopbackPort = socket.localPort
        Thread(
            {
                while (running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    Thread({ serve(client) }, "docworkspace-relay-io").apply {
                        isDaemon = true
                    }.start()
                }
            },
            "docworkspace-relay-accept",
        ).apply { isDaemon = true }.start()
    }

    fun close() {
        running.set(false)
        runCatching { server?.close() }
    }

    private fun serve(client: Socket) {
        var upstream: Socket? = null
        try {
            Log.i("RelayTunnel", "loopback connection accepted; joining via $relayHost:$relayPort")
            client.tcpNoDelay = true
            upstream = Socket(relayHost, relayPort)
            upstream.tcpNoDelay = true
            upstream.soTimeout = 15_000
            val out = upstream.getOutputStream()
            out.write("JOIN $hostFingerprintHex\n".toByteArray(Charsets.US_ASCII))
            out.flush()
            // The PAIRED line is read byte-at-a-time: buffered read-ahead would
            // swallow the first TLS bytes the client has already sent, and
            // losing them corrupts the tunnel before it opens.
            val answer = readControlLine(upstream.getInputStream())
            if (answer != "PAIRED") {
                Log.w("RelayTunnel", "relay refused join: $answer")
                closeQuietly(client)
                closeQuietly(upstream)
                return
            }
            Log.i("RelayTunnel", "tunnel paired; splicing")
            upstream.soTimeout = 0
            splice(client, upstream)
        } catch (error: Throwable) {
            Log.w("RelayTunnel", "tunnel serve failed: $error")
            closeQuietly(client)
            upstream?.let { closeQuietly(it) }
        }
    }

    private fun splice(client: Socket, upstream: Socket) {
        val clientIn = client.getInputStream()
        val clientOut = client.getOutputStream()
        val relayIn = upstream.getInputStream()
        val relayOut = upstream.getOutputStream()
        val toRelay = Thread({ pump(clientIn, relayOut, upstream) }, "docworkspace-relay-up")
        val toClient = Thread({ pump(relayIn, clientOut, client) }, "docworkspace-relay-down")
        toRelay.isDaemon = true
        toClient.isDaemon = true
        toRelay.start()
        toClient.start()
        // The pump threads own the sockets now: each direction closes its
        // destination when its source ends, and the tunnel dies with them.
    }

    private fun pump(source: InputStream, sink: OutputStream, sinkSocket: Socket) {
        val buffer = ByteArray(64 * 1024)
        try {
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                sink.write(buffer, 0, n)
                sink.flush()
            }
        } catch (_: Throwable) {
            // Half-closed tunnels are ordinary: one direction may outlive the other.
        } finally {
            runCatching { sinkSocket.shutdownOutput() }
        }
    }

    private fun closeQuietly(socket: Socket) {
        runCatching { socket.close() }
    }

    companion object {
        private val active = ConcurrentHashMap<String, RelayTunnel>()

        /**
         * One tunnel per relay+fingerprint pair, shared app-wide so repeated
         * probes reuse the loopback listener instead of paying a new bind each
         * time. The tunnel holds no upstream connection while idle, so keeping
         * it alive costs nothing but the loopback socket.
         */
        fun shared(relayAddress: String, hostFingerprintHex: String): RelayTunnel? {
            val parts = relayAddress.trim().split(':')
            if (parts.size != 2) return null
            val host = parts[0].trim()
            val port = parts[1].toIntOrNull() ?: return null
            if (host.isEmpty() || port !in 1..65535) return null
            val cleanFingerprint = hostFingerprintHex.replace(":", "").lowercase()
            if (cleanFingerprint.length != 64) return null
            val key = "$host:$port/$cleanFingerprint"
            return active.getOrPut(key) {
                RelayTunnel(host, port, cleanFingerprint).also { it.start() }
            }
        }

        internal fun readControlLine(input: InputStream): String {
            val line = StringBuilder()
            while (line.length < 64) {
                val b = input.read()
                if (b < 0) throw IOException("relay closed during handshake")
                if (b == '\n'.code) break
                if (b != '\r'.code) line.append(b.toChar())
            }
            return line.toString()
        }
    }
}
