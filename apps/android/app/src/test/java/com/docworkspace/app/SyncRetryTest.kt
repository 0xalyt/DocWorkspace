package com.docworkspace.app

import com.docworkspace.app.core.SyncRetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Retry must be bounded, but waiting must stay free: the backoff only decides
 * *when* the next attempt happens, never whether the edit is kept.
 */
class SyncRetryTest {

    @Test
    fun delayGrowsExponentially() {
        assertEquals(0L, SyncRetry.delayMs(0))
        assertEquals(5_000L, SyncRetry.delayMs(1))
        assertEquals(10_000L, SyncRetry.delayMs(2))
        assertEquals(20_000L, SyncRetry.delayMs(3))
        assertTrue(SyncRetry.delayMs(5) > SyncRetry.delayMs(4))
    }

    @Test
    fun delayIsCapped() {
        assertEquals(5 * 60_000L, SyncRetry.delayMs(12))
        assertEquals(5 * 60_000L, SyncRetry.delayMs(100))
    }

    @Test
    fun neverAttemptedIsDueImmediately() {
        assertEquals(0L, SyncRetry.dueAt(0, 4))
        assertEquals(1_000L + 5_000L, SyncRetry.dueAt(1_000L, 1))
    }

    @Test
    fun retryBudgetEnds() {
        assertFalse(SyncRetry.exhausted(0))
        assertFalse(SyncRetry.exhausted(SyncRetry.MAX_AUTO_ATTEMPTS - 1))
        assertTrue(SyncRetry.exhausted(SyncRetry.MAX_AUTO_ATTEMPTS))
        assertTrue(SyncRetry.exhausted(SyncRetry.MAX_AUTO_ATTEMPTS + 3))
    }
}
