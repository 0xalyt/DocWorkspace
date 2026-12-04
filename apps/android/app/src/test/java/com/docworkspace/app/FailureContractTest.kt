package com.docworkspace.app

import com.docworkspace.app.net.ApiContractException
import com.docworkspace.app.net.ApiException
import com.docworkspace.app.net.FailureKind
import com.docworkspace.app.net.HostFailure
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The failure contract between the host and the phone, pinned so a wrong
 * sentence cannot ship. Every case here is a state the failure-injection suite
 * actually provokes on the host: 401 for a revoked token, 429 for a locked
 * pairing endpoint, 500 for an unwritable index, and a TLS handshake refused by
 * a pin that no longer matches.
 */
class FailureContractTest {

    private fun from(error: Throwable) = HostFailure.from(error)

    @Test
    fun revokedDeviceIsOfferedPairingAgain() {
        val failure = from(
            ApiException(
                401,
                "GET /v1/roots failed",
                """{"ok":false,"error":"DEVICE_REVOKED","detail":"this device is not paired or was revoked"}""",
            ),
        )
        assertEquals(FailureKind.REVOKED, failure.kind)
        assertTrue("a revoked device must be told to pair again", failure.needsPairing)
        assertFalse(failure.canRetry)
    }

    @Test
    fun unpairedDeviceIsSentToPairing() {
        val failure = from(
            ApiException(
                401,
                "GET /v1/roots failed",
                """{"ok":false,"error":"AUTH_REQUIRED","detail":"a device token is required"}""",
            ),
        )
        assertEquals(FailureKind.NOT_PAIRED, failure.kind)
        assertTrue(failure.needsPairing)
    }

    @Test
    fun lockedPairingEndpointAsksForTime() {
        val failure = from(ApiException(429, "POST /v1/pair failed", "{}"))
        assertEquals(FailureKind.SERVER, failure.kind)
        assertTrue(failure.canRetry)
        assertTrue(failure.action.contains("five minutes", ignoreCase = true))
    }

    @Test
    fun unwritableIndexIsReportedAsTheHostFailing() {
        val failure = from(ApiException(500, "POST /v1/ops failed", "{}"))
        assertEquals(FailureKind.SERVER, failure.kind)
        assertTrue(failure.canRetry)
        assertFalse("a server fault must not be described as a pairing problem", failure.needsPairing)
    }

    @Test
    fun missingDocumentIsAnAccessFailure() {
        val failure = from(ApiException(404, "GET /v1/file/x failed", "{}"))
        assertEquals(FailureKind.ACCESS, failure.kind)
    }

    @Test
    fun aDifferentCertificateRequiresPairing() {
        val certificate = CertificateException("certificate fingerprint does not match the pinned one")
        val failure = from(SSLException("handshake failed", certificate))
        assertEquals(FailureKind.TLS, failure.kind)
        assertTrue("a changed certificate can only be fixed by pairing again", failure.needsPairing)
        assertFalse(failure.canRetry)
        assertTrue(failure.title.contains("different PC certificate", ignoreCase = true))
    }

    @Test
    fun aRejectedCertificateIsRetryable() {
        val failure = from(SSLException("handshake failed", CertificateException("not trusted")))
        assertEquals(FailureKind.TLS, failure.kind)
        assertTrue(failure.canRetry)
        assertTrue(failure.action.contains("date and time", ignoreCase = true))
    }

    @Test
    fun anOffPcIsNotAPairingProblem() {
        assertEquals(FailureKind.OFFLINE, from(UnknownHostException("no route")).kind)
        assertEquals(FailureKind.REFUSED, from(ConnectException("refused")).kind)
        val timeout = from(SocketTimeoutException("no answer"))
        assertEquals(FailureKind.TIMEOUT, timeout.kind)
        assertTrue("a timeout may have reached the PC", timeout.canRetry)
        assertFalse(timeout.needsPairing)
    }

    @Test
    fun aDroppedConnectionPromisesDraftsAreSafe() {
        val failure = from(IOException("connection reset"))
        assertEquals(FailureKind.INTERRUPTED, failure.kind)
        assertTrue(failure.draftsSafe)
    }

    @Test
    fun aWrongReplyShapeIsAContractFailure() {
        val failure = from(ApiContractException("/v1/roots", "a web page instead of JSON"))
        assertEquals(FailureKind.CONTRACT, failure.kind)
        assertFalse("retrying a version mismatch cannot help", failure.canRetry)
    }

    @Test
    fun noFailureEverLeaksAnExceptionName() {
        val failures = listOf(
            from(ApiException(401, "x", "{}")),
            from(ApiException(500, "x", "{}")),
            from(ConnectException("Connection refused")),
            from(SocketTimeoutException("timeout")),
            from(IOException("connection reset")),
            from(ApiContractException("/v1/tree", "an empty reply")),
        )
        for (failure in failures) {
            for (text in listOf(failure.title, failure.detail, failure.action)) {
                assertFalse("leaked a class name: $text", text.contains("Exception"))
                assertFalse("leaked a class name: $text", text.contains("java."))
            }
        }
    }
}
