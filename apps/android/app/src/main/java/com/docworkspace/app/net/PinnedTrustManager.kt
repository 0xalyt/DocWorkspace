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

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("client certificates are not used")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("no server certificate")
        val actual = MessageDigest.getInstance("SHA-256")
            .digest(leaf.encoded)
            .joinToString("") { "%02x".format(it) }
        if (actual != expected) {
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
        fun fingerprintOf(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256")
                .digest(certificate.encoded)
                .joinToString("") { "%02x".format(it) }
    }
}
