package com.docworkspace.app

import com.docworkspace.app.data.HostEntity
import com.docworkspace.app.data.validatePairingIdentity
import com.docworkspace.app.net.HostFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Credential recovery may repair only the same pinned workspace identity. */
class PairingRecoveryTest {
    private val fingerprint = "a".repeat(64)

    private fun host(id: String = "host", key: String = fingerprint) = HostEntity(
        id = id,
        name = "Windows PC",
        baseUrl = "https://pc.local:47821",
        fingerprint = key,
        pairedAt = 1,
    )

    @Test
    fun firstPairingAndSamePinnedWorkspaceAreAccepted() {
        validatePairingIdentity(null, "host", fingerprint)
        validatePairingIdentity(host(), "host", fingerprint)
    }

    @Test
    fun aDifferentWorkspaceCannotInheritPreservedOfflineWork() {
        try {
            validatePairingIdentity(host(id = "old-host"), "new-host", fingerprint)
            fail("a different workspace must not replace the pairing")
        } catch (error: HostFailure) {
            assertEquals("This phone is still paired with another PC", error.title)
        }
    }

    @Test
    fun aChangedCertificateIsNotSilentlyTrusted() {
        try {
            validatePairingIdentity(host(), "host", "b".repeat(64))
            fail("a changed certificate must not replace the pinned identity")
        } catch (error: HostFailure) {
            assertEquals("The PC identity changed", error.title)
            assertTrue(error.needsPairing)
        }
    }
}
