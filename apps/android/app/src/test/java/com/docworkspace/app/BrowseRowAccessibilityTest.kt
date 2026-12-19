package com.docworkspace.app

import com.docworkspace.app.core.DocState
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.net.EntryDto
import com.docworkspace.app.ui.attentionRowDescription
import com.docworkspace.app.ui.browseRowDescription
import com.docworkspace.app.ui.recentRowDescription
import com.docworkspace.app.ui.renameSelectionEnd
import com.docworkspace.app.ui.workspaceRowDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseRowAccessibilityTest {
    private val entry = EntryDto(
        fileId = "file-1",
        name = "Notes.md",
        relPath = "Projects/Atlas/Notes.md",
        kind = "file",
        size = 2_048,
        rev = 3,
        contentHash = "hash",
        mtime = 1_700_000_000_000,
        editable = true,
        capability = "markdown",
        mime = "text/markdown",
        missing = false,
    )

    @Test
    fun rowSpeechIncludesTypeLocationProgressAndSyncState() {
        val spoken = browseRowDescription(
            entry = entry,
            state = DocState.WAITING_TO_SYNC,
            fraction = 0.42f,
            restoring = false,
            location = "Projects/Atlas",
            selected = true,
        )

        assertTrue(spoken.startsWith("Notes.md, selected, in Projects/Atlas, Markdown, 2.0 KB,"))
        assertTrue(spoken.endsWith("42 percent complete, Waiting for Windows"))
    }


    @Test
    fun uploadProgressSaysDirectionNotJustCompletion() {
        val spoken = browseRowDescription(
            entry = entry,
            state = null,
            fraction = 0.42f,
            fractionIsUpload = true,
            restoring = false,
            location = null,
            selected = false,
        )

        assertTrue(spoken.contains("42 percent sent to the PC"))
    }

    @Test
    fun rowSpeechIncludesOfflineAvailabilityIndependentlyOfSyncState() {
        val spoken = browseRowDescription(
            entry = entry,
            state = DocState.RECONCILED_WITH_HOST,
            offlinePrepared = true,
            fraction = null,
            restoring = false,
            location = null,
            selected = false,
        )

        assertTrue(spoken.endsWith("offline ready"))
    }

    @Test
    fun missingRowSpeechExplainsTheRestoreAction() {
        val spoken = browseRowDescription(
            entry = entry.copy(missing = true),
            state = null,
            fraction = null,
            restoring = false,
            location = null,
            selected = false,
        )

        assertEquals("Notes.md, missing, tap to restore", spoken)
    }
    @Test
    fun homeRowSpeechIncludesPlaceAndAttentionState() {
        val spoken = recentRowDescription(
            entry = CacheEntry(
                fileId = "file-1",
                hostId = "host",
                rootId = "root",
                relPath = "Projects/Notes.md",
                name = "Notes.md",
                size = 20,
                rev = 1,
                contentHash = "hash",
                localPath = "local",
                cachedAt = 1,
                lastAccess = 1,
                pinned = false,
                pinReason = null,
            ),
            parent = "Projects",
            state = DocState.WAITING_TO_SYNC,
        )

        assertEquals("Notes.md, Projects, Waiting for Windows", spoken)
        assertEquals("Files, 2 shared folders · 3 documents", workspaceRowDescription("Files", "2 shared folders · 3 documents"))
        assertEquals(
            "2 conflicts, Edits are waiting for a decision, action: Review",
            attentionRowDescription("2 conflicts", "Edits are waiting for a decision", "Review"),
        )
    }

    @Test
    fun renameSelectionKeepsTheExtensionUnselected() {
        assertEquals("report".length, renameSelectionEnd("report.txt"))
        assertEquals("archive.tar".length, renameSelectionEnd("archive.tar.gz"))
        assertEquals(".env".length, renameSelectionEnd(".env"))
        assertEquals("README".length, renameSelectionEnd("README"))
    }

}
