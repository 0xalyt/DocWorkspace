package com.docworkspace.app

import com.docworkspace.app.core.BackupFacts
import com.docworkspace.app.core.BackupStatusCopy
import com.docworkspace.app.core.Tone
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupStatusCopyTest {
    @Test
    fun anUnconfiguredHostIsNotDescribedAsProtected() {
        val presentation = BackupStatusCopy.present(
            BackupFacts(false, configured = false, running = false, nextDueAt = null, lastSuccessAt = 0, lastErrorAt = 0, documents = 0, versions = 0),
            now = 10_000,
        )

        assertEquals("Backups are not set up", presentation.title)
        assertEquals(Tone.WARNING, presentation.tone)
    }

    @Test
    fun aVerifiedBackupReportsCountsAndAge() {
        val presentation = BackupStatusCopy.present(
            BackupFacts(true, configured = true, running = false, nextDueAt = null, lastSuccessAt = 1, lastErrorAt = 0, documents = 2, versions = 1),
            now = 2 * 60 * 60 * 1000 + 1,
        )

        assertEquals("Latest backup verified", presentation.title)
        assertEquals("2 documents and 1 revision · about 2 hours ago", presentation.detail)
        assertEquals(Tone.SUCCESS, presentation.tone)
    }

    @Test
    fun aFailureKeepsTheNextRetryVisible() {
        val now = 60 * 60 * 1000L
        val presentation = BackupStatusCopy.present(
            BackupFacts(true, configured = true, running = false, nextDueAt = now + 30 * 60 * 1000, lastSuccessAt = 0, lastErrorAt = now, documents = 0, versions = 0),
            now = now,
        )

        assertEquals("Last backup failed", presentation.title)
        assertEquals(true, presentation.detail.contains("No verified backup has completed yet."))
        assertEquals(true, presentation.detail.contains("in 30 minutes"))
        assertEquals(Tone.WARNING, presentation.tone)
    }

    @Test
    fun pausedStaysVisibleEvenAfterAnOlderVerifiedBackup() {
        val presentation = BackupStatusCopy.present(
            BackupFacts(false, configured = true, running = false, nextDueAt = null, lastSuccessAt = 1, lastErrorAt = 0, documents = 2, versions = 1),
            now = 60_000,
        )

        assertEquals("Backups are paused", presentation.title)
        assertEquals(true, presentation.detail.contains("latest verified backup is still kept"))
        assertEquals(Tone.WARNING, presentation.tone)
    }

    @Test
    fun runningAndPausedStatesAreDistinct() {
        val base = BackupFacts(true, configured = true, running = true, nextDueAt = null, lastSuccessAt = 0, lastErrorAt = 0, documents = 0, versions = 0)
        assertEquals("Backup running now", BackupStatusCopy.present(base, 0).title)
        assertEquals("Backups are paused", BackupStatusCopy.present(base.copy(enabled = false, running = false), 0).title)
    }
}
