package com.docworkspace.app

import com.docworkspace.app.core.RecoveryPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryPolicyTest {
    @Test
    fun emptyAndNonEmptyFilesWithinTheHostSnapshotCapArePromisedAsRestorable() {
        assertTrue(RecoveryPolicy.snapshotEligible(0))
        assertTrue(RecoveryPolicy.snapshotEligible(1))
        assertTrue(RecoveryPolicy.snapshotEligible(RecoveryPolicy.SNAPSHOT_MAX_BYTES))
        assertFalse(RecoveryPolicy.snapshotEligible(RecoveryPolicy.SNAPSHOT_MAX_BYTES + 1))
    }
}
