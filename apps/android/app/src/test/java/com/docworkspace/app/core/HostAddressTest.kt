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
    fun acceptsBracketedIpv6Routes() {
        assertEquals(
            "https://[fd7a:115c:a1e0::2]:47821",
            HostAddress.parse("[fd7a:115c:a1e0::2]:47821"),
        )
        assertEquals(
            "https://[fd7a:115c:a1e0::2]:443",
            HostAddress.parse("https://[fd7a:115c:a1e0::2]:443"),
        )
    }

    @Test
    fun refusesUnbracketedIpv6BecauseThePortIsAmbiguous() {
        assertNull(HostAddress.parse("fd7a:115c:a1e0::2"))
        assertNull(HostAddress.parse("fd7a:115c:a1e0::2]:47821"))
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
    fun observedRoutesKeepManuallySavedFallbacks() {
        val merged = HostAddress.mergeObservedRoutes(
            primary = "https://lan.example:47821",
            reported = listOf("https://lan.example:47821"),
            existing = listOf(
                "https://lan.example:47821",
                "https://garv-pc.tailnet.ts.net:47821",
            ),
        )

        assertEquals(
            listOf("https://lan.example:47821", "https://garv-pc.tailnet.ts.net:47821"),
            HostAddress.routes("https://lan.example:47821", merged),
        )
    }

    @Test
    fun observedRoutesDoNotResurrectRemovedRoutes() {
        val merged = HostAddress.mergeObservedRouteList(
            primary = "https://lan.example:47821",
            reported = listOf("https://lan.example:47821", "https://dead.example:47821"),
            existing = listOf("https://lan.example:47821", "https://manual.example:47821"),
            hidden = listOf("https://dead.example:47821"),
        )

        assertEquals(
            listOf("https://lan.example:47821", "https://manual.example:47821"),
            merged,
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
    fun concurrentProbeDoesNotWaitBehindADeadLeadRoute() {
        val started = System.nanoTime()
        val (route, value) = HostAddress.firstRouteConcurrent(
            listOf("https://dead.example:47821", "https://private.example:47821"),
        ) { candidate ->
            if (candidate.contains("dead")) {
                Thread.sleep(500)
                throw ConnectException("refused")
            }
            Thread.sleep(50)
            "answered"
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals("https://private.example:47821", route)
        assertEquals("answered", value)
        assertTrue("parallel probe took ${elapsedMs}ms", elapsedMs < 350)
    }

    @Test
    fun concurrentProbePrefersTheOrderedRouteWhenItAnswersCloseBehind() {
        val (route, value) = HostAddress.firstRouteConcurrent(
            listOf("https://preferred.example:47821", "https://fallback.example:47821"),
        ) { candidate ->
            if (candidate.contains("preferred")) Thread.sleep(60) else Thread.sleep(20)
            "answered-by-$candidate"
        }

        assertEquals("https://preferred.example:47821", route)
        assertEquals("answered-by-https://preferred.example:47821", value)
    }

    @Test
    fun concurrentProbeDoesNotWaitBehindADistantPreferredRoute() {
        val started = System.nanoTime()
        val (route, _) = HostAddress.firstRouteConcurrent(
            listOf("https://slow.example:47821", "https://fast.example:47821"),
        ) { candidate ->
            if (candidate.contains("slow")) Thread.sleep(500) else Thread.sleep(20)
            "answered"
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertEquals("https://fast.example:47821", route)
        assertTrue("fallback waited too long: ${elapsedMs}ms", elapsedMs < 250)
    }

    @Test
    fun concurrentProbeDoesNotLetAFastWrongCertificateHideAValidRoute() {
        val (route, value) = HostAddress.firstRouteConcurrent(
            listOf("https://stale.example:47821", "https://valid.example:47821"),
        ) { candidate ->
            if (candidate.contains("stale")) throw IOException("host certificate fingerprint mismatch")
            Thread.sleep(80)
            "valid answer"
        }
        assertEquals("https://valid.example:47821", route)
        assertEquals("valid answer", value)
    }

    @Test
    fun concurrentProbeReportsTheMostInformativeFailureWhenNothingAnswers() {
        try {
            HostAddress.firstRouteConcurrent(
                listOf("https://wrong.example:47821", "https://dead.example:47821"),
            ) { candidate ->
                if (candidate.contains("wrong")) throw IOException("host certificate fingerprint mismatch")
                Thread.sleep(60)
                throw ConnectException("refused")
            }
            fail("expected the certificate failure")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("fingerprint"))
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
            HostAddress.RouteKind.RELAY,
            HostAddress.routeKind("https://127.0.0.1:47821"),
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
    fun relayLoopbackRoutesNeverPersistAsObservedRoutes() {
        val merged = HostAddress.mergeObservedRouteList(
            "https://127.0.0.1:39779",
            listOf("https://192.168.1.20:47821"),
            listOf("https://192.168.1.20:47821", "https://127.0.0.1:39779"),
        )
        assertTrue(merged.none { HostAddress.routeKind(it) == HostAddress.RouteKind.RELAY })
        assertTrue("https://192.168.1.20:47821" in merged)
    }

    @Test
    fun ipv6RouteKindsRecogniseTailscaleUlaWithoutTrustingTheAddress() {
        assertEquals(
            HostAddress.RouteKind.PRIVATE_OVERLAY,
            HostAddress.routeKind("https://[fd7a:115c:a1e0::2]:47821"),
        )
        assertEquals(
            HostAddress.RouteKind.LOCAL_NETWORK,
            HostAddress.routeKind("https://[fd42::2]:47821"),
        )
        assertEquals(
            HostAddress.RouteKind.CUSTOM_ROUTE,
            HostAddress.routeKind("https://[2001:db8::2]:47821"),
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

    @Test
    fun storedPrivateRouteDoesNotKeepLeadingWhenNoVpnIsVisible() {
        val private = "https://100.64.1.2:47821"
        val lan = "https://192.168.1.20:47821"

        assertEquals(
            listOf(lan, private),
            HostAddress.orderRoutesForNetwork(
                listOf(private, lan),
                emptyMap(),
                vpnActive = false,
                lastWorkingRoute = private,
            ),
        )
    }

    @Test
    fun networkOrderingNeverDropsOrDuplicatesRoutes() {
        val routes = listOf(
            "https://100.64.1.2:47821",
            "https://192.168.1.20:47821",
            "https://pc.example.com:47821",
        )
        val lasts = listOf<String?>(null) + routes + "https://gone.example:47821"
        for (vpn in listOf(false, true)) {
            for (last in lasts) {
                val ordered = HostAddress.orderRoutesForNetwork(routes, emptyMap(), vpn, last)
                assertEquals("vpn=$vpn last=$last", routes.toSet(), ordered.toSet())
                assertEquals("vpn=$vpn last=$last", routes.size, ordered.size)
                if (!vpn) {
                    val firstPrivate = ordered.indexOfFirst {
                        HostAddress.routeKind(it) == HostAddress.RouteKind.PRIVATE_OVERLAY
                    }
                    val firstNonPrivate = ordered.indexOfFirst {
                        HostAddress.routeKind(it) != HostAddress.RouteKind.PRIVATE_OVERLAY
                    }
                    assertTrue(
                        "without visible VPN a non-private route must lead: $ordered",
                        firstNonPrivate == 0,
                    )
                    assertTrue(
                        "private routes must remain as fallbacks: $ordered",
                        firstPrivate == -1 || firstPrivate > firstNonPrivate,
                    )
                }
            }
        }
    }

    @Test
    fun verifiedManualRouteBecomesFirstFallbackWithoutDisplacingCurrentRoute() {
        val current = "https://192.168.1.20:47821"
        val oldFallback = "https://old.example:47821"
        val private = "https://100.64.1.2:47821"

        assertEquals(
            listOf(current, private, oldFallback),
            HostAddress.insertionOrder(listOf(current, oldFallback), private, verified = true),
        )
        assertEquals(
            listOf(current, oldFallback, private),
            HostAddress.insertionOrder(listOf(current, oldFallback), private, verified = false),
        )
        assertEquals(
            listOf(current, oldFallback),
            HostAddress.insertionOrder(listOf(current, oldFallback), current, verified = true),
        )
    }
}
