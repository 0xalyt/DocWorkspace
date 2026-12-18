package com.docworkspace.app.core

/** Phone-side facts that can be detected without claiming they prove the correct private network. */
data class RemotePhoneFacts(
    val tailscaleInstalled: Boolean,
    val vpnActive: Boolean,
)

enum class RemoteAccessStep {
    WORKING_NOW,
    PROVEN_BEFORE,
    INSTALL_TAILSCALE,
    CONNECT_VPN,
    ADD_PRIVATE_ROUTE,
    CHECK_PRIVATE_ROUTE,
}

/**
 * Chooses the next honest remote-access action. Tailscale is the recommended
 * path, not a requirement: any VPN/active private overlay can carry the pinned
 * host route. A prior authenticated success is evidence, never a promise.
 */
object RemoteAccessGuide {
    fun nextStep(
        privateRouteAnswering: Boolean,
        privateRouteProvenBefore: Boolean,
        hasPrivateRoute: Boolean,
        tailscaleInstalled: Boolean,
        vpnActive: Boolean,
    ): RemoteAccessStep = when {
        privateRouteAnswering -> RemoteAccessStep.WORKING_NOW
        // Earlier proof is evidence, not the next action. If the VPN is off
        // now, the useful action is still to connect it before spending time
        // probing an address that cannot be carried yet.
        !vpnActive && !tailscaleInstalled -> RemoteAccessStep.INSTALL_TAILSCALE
        !vpnActive -> RemoteAccessStep.CONNECT_VPN
        !hasPrivateRoute -> RemoteAccessStep.ADD_PRIVATE_ROUTE
        privateRouteProvenBefore -> RemoteAccessStep.PROVEN_BEFORE
        else -> RemoteAccessStep.CHECK_PRIVATE_ROUTE
    }
}
