package com.docworkspace.app

import com.docworkspace.app.core.RemoteAccessGuide
import com.docworkspace.app.core.RemoteAccessStep
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteAccessGuideTest {
    @Test
    fun authenticatedSuccessIsStrongestEvidence() {
        assertEquals(
            RemoteAccessStep.WORKING_NOW,
            RemoteAccessGuide.nextStep(
                privateRouteAnswering = true,
                privateRouteProvenBefore = true,
                hasPrivateRoute = true,
                tailscaleInstalled = false,
                vpnActive = false,
            ),
        )
        assertEquals(
            RemoteAccessStep.INSTALL_TAILSCALE,
            RemoteAccessGuide.nextStep(
                privateRouteAnswering = false,
                privateRouteProvenBefore = true,
                hasPrivateRoute = true,
                tailscaleInstalled = false,
                vpnActive = false,
            ),
        )
    }


    @Test
    fun priorProofDoesNotHideConnectVpnWhenTransportIsOff() {
        assertEquals(
            RemoteAccessStep.CONNECT_VPN,
            RemoteAccessGuide.nextStep(
                privateRouteAnswering = false,
                privateRouteProvenBefore = true,
                hasPrivateRoute = true,
                tailscaleInstalled = true,
                vpnActive = false,
            ),
        )
        assertEquals(
            RemoteAccessStep.PROVEN_BEFORE,
            RemoteAccessGuide.nextStep(
                privateRouteAnswering = false,
                privateRouteProvenBefore = true,
                hasPrivateRoute = true,
                tailscaleInstalled = true,
                vpnActive = true,
            ),
        )
    }

    @Test
    fun installThenConnectThenAddThenCheckIsTheGuidedOrder() {
        fun step(installed: Boolean, vpn: Boolean, route: Boolean) = RemoteAccessGuide.nextStep(
            privateRouteAnswering = false,
            privateRouteProvenBefore = false,
            hasPrivateRoute = route,
            tailscaleInstalled = installed,
            vpnActive = vpn,
        )

        assertEquals(RemoteAccessStep.INSTALL_TAILSCALE, step(installed = false, vpn = false, route = false))
        assertEquals(RemoteAccessStep.CONNECT_VPN, step(installed = true, vpn = false, route = false))
        assertEquals(RemoteAccessStep.ADD_PRIVATE_ROUTE, step(installed = true, vpn = true, route = false))
        assertEquals(RemoteAccessStep.CHECK_PRIVATE_ROUTE, step(installed = true, vpn = true, route = true))
    }

    @Test
    fun anotherVpnCanStillLeadToAddingThePcRoute() {
        assertEquals(
            RemoteAccessStep.ADD_PRIVATE_ROUTE,
            RemoteAccessGuide.nextStep(
                privateRouteAnswering = false,
                privateRouteProvenBefore = false,
                hasPrivateRoute = false,
                tailscaleInstalled = false,
                vpnActive = true,
            ),
        )
    }
}

class RemoteRelayGuideTest {
    @Test
    fun relayAnsweringIsTheStrongestEvidence() {
        assertEquals(
            RemoteAccessStep.WORKING_NOW,
            RemoteAccessGuide.nextStep(
                privateRouteAnswering = false,
                privateRouteProvenBefore = false,
                hasPrivateRoute = false,
                tailscaleInstalled = false,
                vpnActive = false,
                relayAnswering = true,
                hasRelay = true,
            ),
        )
    }

    @Test
    fun configuredRelayIsACompleteSetupWithoutAnythingToInstall() {
        assertEquals(
            RemoteAccessStep.RELAY_READY,
            RemoteAccessGuide.nextStep(
                privateRouteAnswering = false,
                privateRouteProvenBefore = false,
                hasPrivateRoute = false,
                tailscaleInstalled = false,
                vpnActive = false,
                relayAnswering = false,
                hasRelay = true,
            ),
        )
    }

    @Test
    fun noRelayFallsBackToTheTailscaleGuidedOrder() {
        assertEquals(
            RemoteAccessStep.INSTALL_TAILSCALE,
            RemoteAccessGuide.nextStep(
                privateRouteAnswering = false,
                privateRouteProvenBefore = false,
                hasPrivateRoute = false,
                tailscaleInstalled = false,
                vpnActive = false,
                relayAnswering = false,
                hasRelay = false,
            ),
        )
    }
}

class RemoteRoutePriorityTest {
    @Test
    fun vpnEvidenceOnlyReordersNeverRemovesRoutes() {
        val routes = listOf(
            "https://192.168.1.20:47821",
            "https://100.64.1.2:47821",
            "https://pc.example.com:47821",
        )
        val prioritized = com.docworkspace.app.core.HostAddress.prioritizeRoutes(
            routes,
            emptyMap(),
            vpnActive = true,
        )
        assertEquals(
            listOf(
                "https://100.64.1.2:47821",
                "https://192.168.1.20:47821",
                "https://pc.example.com:47821",
            ),
            prioritized,
        )
        assertEquals(routes.toSet(), prioritized.toSet())
        assertEquals(routes, com.docworkspace.app.core.HostAddress.prioritizeRoutes(routes, emptyMap(), vpnActive = false))
    }

    @Test
    fun staleLanSuccessDoesNotLeadWhenVpnBecomesActive() {
        val routes = listOf(
            "https://192.168.1.20:47821",
            "https://100.64.1.2:47821",
        )
        assertEquals(
            listOf("https://100.64.1.2:47821", "https://192.168.1.20:47821"),
            com.docworkspace.app.core.HostAddress.orderRoutesForNetwork(
                routes,
                emptyMap(),
                vpnActive = true,
                lastWorkingRoute = "https://192.168.1.20:47821",
            ),
        )
    }

    @Test
    fun staleOverlaySuccessDoesNotHideLanAfterVpnDisconnects() {
        val routes = listOf(
            "https://192.168.1.20:47821",
            "https://100.64.1.2:47821",
        )
        assertEquals(
            routes,
            com.docworkspace.app.core.HostAddress.orderRoutesForNetwork(
                routes,
                emptyMap(),
                vpnActive = false,
                lastWorkingRoute = "https://100.64.1.2:47821",
            ),
        )
    }

    @Test
    fun matchingLastSuccessStillLeadsAndFallbacksRemain() {
        val routes = listOf(
            "https://192.168.1.20:47821",
            "https://100.64.1.2:47821",
        )
        assertEquals(
            listOf("https://100.64.1.2:47821", "https://192.168.1.20:47821"),
            com.docworkspace.app.core.HostAddress.orderRoutesForNetwork(
                routes,
                emptyMap(),
                vpnActive = true,
                lastWorkingRoute = "https://100.64.1.2:47821",
            ),
        )
    }
}


class RouteQrParserTest {
    @Test
    fun routeQrAcceptsOnlyOnePlainHttpsRoute() {
        assertEquals(
            "https://100.64.1.2:47821",
            com.docworkspace.app.core.RouteQrParser.parse("https://100.64.1.2:47821"),
        )
        assertEquals(null, com.docworkspace.app.core.RouteQrParser.parse("http://100.64.1.2:47821"))
        assertEquals(null, com.docworkspace.app.core.RouteQrParser.parse("{\"url\":\"https://100.64.1.2:47821\"}"))
        assertEquals(null, com.docworkspace.app.core.RouteQrParser.parse("https://a.example.com\nhttps://b.example.com"))
    }
}
