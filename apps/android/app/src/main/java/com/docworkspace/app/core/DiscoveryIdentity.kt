package com.docworkspace.app.core

/**
 * DNS-SD metadata is only a hint. It may select a route candidate for an
 * already-paired host, but it can never create trust or skip the TLS probe.
 */
object DiscoveryIdentity {
    fun matches(
        expectedHostId: String,
        expectedFingerprint: String,
        candidateHostId: String?,
        candidateFingerprint: String?,
    ): Boolean {
        return candidateHostId == expectedHostId &&
            !expectedHostId.isBlank() &&
            candidateFingerprint?.lowercase() == expectedFingerprint.lowercase() &&
            expectedFingerprint.length == 64
    }
}
