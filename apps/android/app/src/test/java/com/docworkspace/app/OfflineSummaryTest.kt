package com.docworkspace.app

import com.docworkspace.app.core.OfflineSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineSummaryTest {
    @Test
    fun emptyPhoneIsPlain() {
        assertEquals(
            "Nothing kept on this phone yet",
            OfflineSummary.subtitle(pinnedCount = 0, totalCount = 0, totalBytes = 0),
        )
    }

    @Test
    fun cacheIsNotMisdescribedAsProtectedOfflineCopies() {
        assertEquals(
            "6 cached copies · 743 B on this phone",
            OfflineSummary.subtitle(pinnedCount = 0, totalCount = 6, totalBytes = 743),
        )
    }

    @Test
    fun pinnedCountIsDistinctFromTotalLocalCopies() {
        assertEquals(
            "1 copy kept offline · 5 cached copies · 743 B on this phone",
            OfflineSummary.subtitle(pinnedCount = 1, totalCount = 6, totalBytes = 743),
        )
    }

    @Test
    fun largeCountsAreGroupedAndPinnedCopiesAreNotRepeated() {
        assertEquals(
            "12,375 copies kept offline · 3 cached copies · 213.6 KB on this phone",
            OfflineSummary.subtitle(pinnedCount = 12_375, totalCount = 12_378, totalBytes = 218_727),
        )
        assertEquals(
            "12,375 copies kept offline · 213.6 KB on this phone",
            OfflineSummary.subtitle(pinnedCount = 12_375, totalCount = 12_375, totalBytes = 218_727),
        )
    }

    @Test
    fun failedOutboxRowsAreAttentionNotWaiting() {
        val summary = OfflineSummary.pendingSummary(
            listOf(
                OfflineSummary.PendingOperation("FAILED", "permission denied"),
                OfflineSummary.PendingOperation("UNKNOWN", null),
                OfflineSummary.PendingOperation("QUEUED", null),
            ),
        )
        assertEquals(1, summary.waiting)
        assertEquals(0, summary.decisions)
        assertEquals(2, summary.failures)
        assertEquals(2, summary.attention)
        assertEquals("1 change waiting · 2 changes need attention", OfflineSummary.pendingTitle(summary))
        assertEquals(
            "1 change needs attention",
            OfflineSummary.pendingTitle(
                OfflineSummary.pendingSummary(
                    listOf(
                        OfflineSummary.PendingOperation("FAILED", "permission denied"),
                    ),
                ),
            ),
        )
        assertEquals(
            "2 changes need attention",
            OfflineSummary.pendingTitle(
                OfflineSummary.pendingSummary(
                    listOf(
                        OfflineSummary.PendingOperation("FAILED", "permission denied"),
                        OfflineSummary.PendingOperation("FAILED", "permission denied"),
                    ),
                ),
            ),
        )
    }

    @Test
    fun conflictMarkersAreExplainedAsDecisionsSeparateFromSyncFailures() {
        val summary = OfflineSummary.pendingSummary(
            listOf(
                OfflineSummary.PendingOperation("FAILED", "conflict awaiting resolution"),
                OfflineSummary.PendingOperation("FAILED", "permission denied"),
                OfflineSummary.PendingOperation("QUEUED", null),
            ),
        )

        assertEquals(1, summary.waiting)
        assertEquals(1, summary.decisions)
        assertEquals(1, summary.failures)
        assertEquals(2, summary.attention)
        assertEquals(
            "1 conflict is waiting for your decision. 1 change could not be sent.",
            OfflineSummary.pendingAttentionBody(summary),
        )
    }

    @Test
    fun conflictOnlyAttentionUsesPlainDecisionLanguage() {
        val summary = OfflineSummary.pendingSummary(
            listOf(
                OfflineSummary.PendingOperation("FAILED", "conflict awaiting resolution"),
                OfflineSummary.PendingOperation("FAILED", "conflict awaiting resolution"),
            ),
        )

        assertEquals(2, summary.decisions)
        assertEquals(0, summary.failures)
        assertEquals(
            "2 conflicts are waiting for your decision.",
            OfflineSummary.pendingAttentionBody(summary),
        )
    }
}
