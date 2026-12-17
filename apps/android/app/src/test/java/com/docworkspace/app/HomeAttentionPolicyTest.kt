package com.docworkspace.app

import com.docworkspace.app.core.HomeAttentionPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAttentionPolicyTest {
    @Test
    fun conflictMarkersAreNotIndependentFailures() {
        assertTrue(HomeAttentionPolicy.isConflictMarker("FAILED", HomeAttentionPolicy.CONFLICT_MARKER_DETAIL))
        assertFalse(HomeAttentionPolicy.isIndependentFailure("FAILED", HomeAttentionPolicy.CONFLICT_MARKER_DETAIL))
    }

    @Test
    fun realFailuresAndUnknownOutcomesRemainIndependent() {
        assertTrue(HomeAttentionPolicy.isIndependentFailure("FAILED", "the saved bytes are unavailable"))
        assertTrue(HomeAttentionPolicy.isIndependentFailure("UNKNOWN", "no answer arrived"))
        assertFalse(HomeAttentionPolicy.isIndependentFailure("QUEUED", null))
    }
}
