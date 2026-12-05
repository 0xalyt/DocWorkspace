package com.docworkspace.app.net

import android.os.Build
import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Offers the hybrid X25519MLKEM768 group to the host before the handshake.
 *
 * Android's platform Conscrypt does not enable post-quantum key exchange by
 * default, so a phone talking to a host that prefers it still negotiates
 * classical X25519 unless the client names the group. Naming it is enough: the
 * host's TLS stack (rustls with `prefer-post-quantum`) picks the hybrid group
 * when the client offers it, and falls back to X25519 for every device whose
 * Conscrypt predates ML-KEM.
 *
 * The classical groups stay in the list on purpose. Offering only the hybrid
 * would turn an unsupported group into a failed connection, which is the one
 * outcome worse than a classical handshake.
 *
 * If `setNamedGroups` throws — an older Conscrypt that does not know the name —
 * the platform defaults are left exactly as they were. There is no downgrade
 * path here that weakens a handshake that would otherwise have happened: the
 * groups being added are strictly additional, and X25519 remains acceptable.
 */
internal class PqSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(): Socket = tune(delegate.createSocket())

    override fun createSocket(host: String?, port: Int): Socket = tune(delegate.createSocket(host, port))

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        tune(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress?, port: Int): Socket = tune(delegate.createSocket(host, port))

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = tune(delegate.createSocket(address, port, localAddress, localPort))

    override fun createSocket(socket: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
        tune(delegate.createSocket(socket, host, port, autoClose))

    private fun tune(socket: Socket): Socket {
        if (socket is SSLSocket) offerHybridGroup(socket)
        return socket
    }

    companion object {
        /** Most preferred first; the host selects the first it also supports. */
        val PREFERRED_GROUPS = arrayOf("X25519MLKEM768", "X25519", "secp256r1")

        private fun offerHybridGroup(socket: SSLSocket) {
            // SSLParameters.setNamedGroups is not part of the Android SDK surface
            // this project compiles against, even where the runtime provider
            // implements it. Reflection is the only way to reach it without
            // raising compileSdk just for one setter; every failure below is a
            // provider that cannot express a group list, where the platform
            // defaults are the correct behaviour.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
            try {
                val params = socket.sslParameters
                val setter = params.javaClass.getMethod("setNamedGroups", Array<String>::class.java)
                setter.invoke(params, PREFERRED_GROUPS)
                socket.sslParameters = params
            } catch (_: NoSuchMethodException) {
                // Provider without named-group support: classical defaults apply.
            } catch (_: ReflectiveOperationException) {
                // Invocation refused, or an older Conscrypt rejecting the name.
            } catch (_: IllegalArgumentException) {
                // The group list itself was rejected; keep platform defaults.
            }
        }
    }
}
