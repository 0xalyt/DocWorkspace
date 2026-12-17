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
            "No files kept offline · 6 copies · 743 B on this phone",
            OfflineSummary.subtitle(pinnedCount = 0, totalCount = 6, totalBytes = 743),
        )
    }

    @Test
    fun pinnedCountIsDistinctFromTotalLocalCopies() {
        assertEquals(
            "1 copy kept offline · 6 copies · 743 B on this phone",
            OfflineSummary.subtitle(pinnedCount = 1, totalCount = 6, totalBytes = 743),
        )
    }

    @Test
    fun failedOutboxRowsAreAttentionNotWaiting() {
        val summary = OfflineSummary.pendingSummary(listOf("FAILED", "UNKNOWN", "QUEUED"))
        assertEquals(1, summary.waiting)
        assertEquals(2, summary.attention)
        assertEquals("1 change waiting · 2 changes need attention", OfflineSummary.pendingTitle(summary))
        assertEquals(
            "2 changes need attention",
            OfflineSummary.pendingTitle(OfflineSummary.pendingSummary(listOf("FAILED", "FAILED"))),
        )
    }
}
