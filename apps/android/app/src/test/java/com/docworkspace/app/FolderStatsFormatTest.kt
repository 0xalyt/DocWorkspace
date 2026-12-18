package com.docworkspace.app

import com.docworkspace.app.core.FolderStatsFormat
import com.docworkspace.app.net.FolderStatsDto
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderStatsFormatTest {
    @Test
    fun completeFolderCountsFilesFoldersAndBytes() {
        val text = FolderStatsFormat.summary(
            FolderStatsDto(fileCount = 8, folderCount = 2, totalBytes = 14 * 1024 * 1024),
        )
        assertEquals("8 files · 2 folders · 14 MB", text)
    }

    @Test
    fun partialFolderCountIsExplicitlyALowerBoundAndExplainsGaps() {
        val text = FolderStatsFormat.summary(
            FolderStatsDto(
                fileCount = 100,
                folderCount = 1,
                totalBytes = 1024,
                linkCount = 1,
                notCountedCount = 2,
                complete = false,
            ),
        )
        assertEquals("At least 100 files · 1 folder · 1.0 KB · 1 link not counted · 2 items could not be counted", text)
    }

    @Test
    fun partialCountWithNoCompletedEntriesDoesNotSoundLikeAnEmptyFolder() {
        val text = FolderStatsFormat.summary(FolderStatsDto(complete = false, truncatedReason = "counting took too long"))
        assertEquals("contents not fully counted · 0 B", text)
    }

    @Test
    fun emptyFolderDoesNotInventContents() {
        assertEquals("no files or folders · 0 B", FolderStatsFormat.summary(FolderStatsDto()))
    }
}
