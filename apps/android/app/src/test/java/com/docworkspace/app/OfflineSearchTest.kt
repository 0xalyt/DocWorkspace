package com.docworkspace.app

import com.docworkspace.app.core.OfflineSearch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineSearchTest {
    @Test
    fun blankQueryMatchesEverything() {
        assertTrue(OfflineSearch.matches("notes.txt", "docs/notes.txt", "  "))
    }

    @Test
    fun nameAndPathMatchWithoutCase() {
        assertTrue(OfflineSearch.matches("Notes.TXT", "docs/Notes.TXT", "notes"))
        assertTrue(OfflineSearch.matches("notes.txt", "Archive/docs/notes.txt", "archive"))
    }

    @Test
    fun everyTypedWordMustMatch() {
        assertTrue(OfflineSearch.matches("meeting-notes.txt", "docs/meeting-notes.txt", "meeting docs"))
        assertFalse(OfflineSearch.matches("meeting-notes.txt", "docs/meeting-notes.txt", "meeting missing"))
    }
}
