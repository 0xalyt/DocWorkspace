package com.docworkspace.app.net

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/**
 * Certificate pinning. The host uses a self-signed certificate created at
 * first launch, so the QR code carries the SHA-256 fingerprint of its DER
 * encoding and only that exact certificate is accepted.
 */
class PinnedTrustManager(expectedSha256: String) : X509TrustManager {

    private val expected = expectedSha256.replace(":", "").lowercase()
    private val expectedBytes: ByteArray? = decodeHex(expected)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("client certificates are not used")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("no server certificate")
        val actualBytes = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
        val actual = actualBytes.joinToString("") { "%02x".format(it) }
        // Compare in constant time where possible. The value is a public
        // certificate hash rather than a secret, but an equality that returns
        // early is a habit worth not having in a trust decision.
        val equal = when (val want = expectedBytes) {
            null -> actual == expected
            else -> MessageDigest.isEqual(want, actualBytes)
        }
        if (!equal) {
            throw CertificateException(
                "host certificate fingerprint mismatch " +
                    "(expected ${expected.take(12)}…, received ${actual.take(12)}…)",
            )
        }
        // Validity is the only remaining check: a wrong clock on the phone is a
        // real failure, while a stale hostname is not (identity is the key).
        leaf.checkValidity()
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    companion object {
        private fun decodeHex(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val high = Character.digit(hex[i * 2], 16)
                val low = Character.digit(hex[i * 2 + 1], 16)
                if (high < 0 || low < 0) return null
                out[i] = ((high shl 4) or low).toByte()
            }
            return out
        }

        fun fingerprintOf(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256")
                .digest(certificate.encoded)
                .joinToString("") { "%02x".format(it) }
    }
}
