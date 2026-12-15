package com.docworkspace.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryIdentityTest {
    private val hostId = "host-123"
    private val fingerprint = "a".repeat(64)

    @Test
    fun exactHostIdAndFingerprintSelectRouteCandidate() {
        assertTrue(
            DiscoveryIdentity.matches(
                expectedHostId = hostId,
                expectedFingerprint = fingerprint,
                candidateHostId = hostId,
                candidateFingerprint = fingerprint.uppercase(),
            ),
        )
    }

    @Test
    fun wrongIdentityNeverSelectsRouteCandidate() {
        assertFalse(DiscoveryIdentity.matches(hostId, fingerprint, "other-host", fingerprint))
        assertFalse(DiscoveryIdentity.matches(hostId, fingerprint, hostId, "b".repeat(64)))
        assertFalse(DiscoveryIdentity.matches(hostId, fingerprint, null, fingerprint))
        assertFalse(DiscoveryIdentity.matches(hostId, fingerprint, hostId, null))
    }
}
