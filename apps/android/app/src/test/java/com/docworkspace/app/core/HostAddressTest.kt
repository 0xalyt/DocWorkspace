package com.docworkspace.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.ConnectException

/**
 * The phone's route to its PC is editable, so the parsing has to be strict:
 * anything it accepts is used for a certificate-pinned TLS connection.
 */
class HostAddressTest {
    @Test
    fun addsTheDefaultPortWhenNoneIsGiven() {
        assertEquals("https://garv-pc:47821", HostAddress.parse("garv-pc"))
        assertEquals("https://192.168.71.34:47821", HostAddress.parse("192.168.71.34"))
    }

    @Test
    fun keepsAnExplicitPort() {
        assertEquals("https://192.168.71.34:47830", HostAddress.parse("192.168.71.34:47830"))
        assertEquals(
            "https://garv-pc.tailnet.ts.net:443",
            HostAddress.parse("https://garv-pc.tailnet.ts.net:443"),
        )
    }

    @Test
    fun acceptsTrailingSlashAndSurroundingSpace() {
        assertEquals("https://garv-pc:47821", HostAddress.parse("  https://garv-pc/  "))
    }

    @Test
    fun refusesPlainHttpBecauseEveryRequestIsPinned() {
        assertNull(HostAddress.parse("http://garv-pc:47821"))
    }

    @Test
    fun refusesPathsAndCredentials() {
        assertNull(HostAddress.parse("https://garv-pc:47821/files"))
        assertNull(HostAddress.parse("garv-pc@evil:47821"))
        assertNull(HostAddress.parse("https://  garv-pc:47821"))
    }

    @Test
    fun refusesBadPortsAndEmptyHosts() {
        assertNull(HostAddress.parse("garv-pc:0"))
        assertNull(HostAddress.parse("garv-pc:70000"))
        assertNull(HostAddress.parse("garv-pc:abc"))
        assertNull(HostAddress.parse(":47821"))
        assertNull(HostAddress.parse(""))
    }

    @Test
    fun routeListLeadsWithPrimaryAndDeduplicates() {
        val routes = HostAddress.routes(
            "https://lan.example:47821",
            "https://lan.example:47821|https://overlay.example:47821|bad_host/with slash|https://overlay.example:47821",
        )
        assertEquals(
            listOf("https://lan.example:47821", "https://overlay.example:47821"),
            routes,
        )
    }

    @Test
    fun routeListFromEmptyStoredKeepsPrimaryOnly() {
        assertEquals(
            listOf("https://lan.example:47821"),
            HostAddress.routes("https://lan.example:47821", ""),
        )
    }

    @Test
    fun encodeRoutesRoundTrips() {
        val encoded = HostAddress.encodeRoutes(
            "https://lan.example:47821",
            listOf("https://overlay.example:47821", "https://lan.example:47821"),
        )
        assertEquals(
            listOf("https://lan.example:47821", "https://overlay.example:47821"),
            HostAddress.routes("https://lan.example:47821", encoded),
        )
    }

    @Test
    fun unreachableRouteIsMissWrongCertificateIsNot() {
        assertTrue(HostAddress.isRouteMiss(ConnectException("Connection refused")))
        assertTrue(HostAddress.isRouteMiss(IOException("timeout")))
        assertFalse(HostAddress.isRouteMiss(IOException("host certificate fingerprint mismatch")))
        assertFalse(HostAddress.isRouteMiss(IOException("handshake failed: certificate expired")))
    }

    @Test
    fun firstRouteKeepsTryingUntilOneAnswers() {
        var tries = 0
        val (route, value) = HostAddress.firstRoute(
            listOf("https://a:47821", "https://b:47821"),
        ) { r ->
            tries++
            if (r.contains("://a")) throw ConnectException("refused")
            "answered-by-$r"
        }
        assertEquals("https://b:47821", route)
        assertEquals("answered-by-https://b:47821", value)
        assertEquals(2, tries)
    }

    @Test
    fun firstRouteStopsOnCertificateFailure() {
        var tries = 0
        try {
            HostAddress.firstRoute(listOf("https://a:47821", "https://b:47821")) { _ ->
                tries++
                throw IOException("host certificate fingerprint mismatch")
            }
            fail("expected the certificate failure to be thrown")
        } catch (e: IOException) {
            assertEquals(1, tries)
        }
    }

    @Test
    fun firstRouteThrowsLastMissWhenNoneAnswer() {
        try {
            HostAddress.firstRoute(listOf("https://a:47821")) { throw ConnectException("refused") }
            fail("expected a failure")
        } catch (e: ConnectException) {
            assertEquals("refused", e.message)
        }
    }

    @Test
    fun routeKindsDistinguishLanOverlayAndCustomRoutes() {
        assertEquals(
            HostAddress.RouteKind.LOCAL_NETWORK,
            HostAddress.routeKind("https://192.168.1.20:47821"),
        )
        assertEquals(
            HostAddress.RouteKind.LOCAL_NETWORK,
            HostAddress.routeKind("https://garv-pc.local:47821"),
        )
        assertEquals(
            HostAddress.RouteKind.PRIVATE_OVERLAY,
            HostAddress.routeKind("https://100.101.102.103:47821"),
        )
        assertEquals(
            HostAddress.RouteKind.PRIVATE_OVERLAY,
            HostAddress.routeKind("https://garv-pc.tailnet.ts.net:47821"),
        )
        assertEquals(
            HostAddress.RouteKind.CUSTOM_ROUTE,
            HostAddress.routeKind("https://pc.example.com:47821"),
        )
    }

    @Test
    fun interfaceEvidenceCanIdentifyWireguardWithoutChangingIdentityRules() {
        assertEquals(
            HostAddress.RouteKind.LOCAL_NETWORK,
            HostAddress.routeKind("https://10.8.0.2:47821"),
        )
        assertEquals(
            HostAddress.RouteKind.PRIVATE_OVERLAY,
            HostAddress.routeKind("https://10.8.0.2:47821", "wg0"),
        )
        assertEquals(
            HostAddress.RouteKind.PRIVATE_OVERLAY,
            HostAddress.routeKind("https://10.8.0.2:47821", "Tailscale"),
        )
    }

    @Test
    fun routeMetaRoundTripsOnlyUsableUrls() {
        val encoded = HostAddress.encodeRouteMeta(
            mapOf(
                "https://10.8.0.2:47821" to "wg0",
                "not a url" to "bad",
            ),
        )
        assertEquals(
            mapOf("https://10.8.0.2:47821" to "wg0"),
            HostAddress.decodeRouteMeta(encoded),
        )
    }
}
