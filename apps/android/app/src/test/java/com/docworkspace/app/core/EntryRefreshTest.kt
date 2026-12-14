package com.docworkspace.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Priority 1 rules, as pure functions: after a confirmed entry change the
 * visible folder must update at once. These tests pin the refresh targets
 * the screen uses, so a future edit cannot reload the moved item as if it
 * were the folder being viewed.
 */
class EntryRefreshTest {

    @Test
    fun parentOfSplitsAtTheLastSlash() {
        assertEquals("", EntryRefresh.parentOf("a.txt"))
        assertEquals("Notes", EntryRefresh.parentOf("Notes/a.txt"))
        assertEquals("Notes/2026", EntryRefresh.parentOf("Notes/2026/a.txt"))
    }

    @Test
    fun renameReloadsTheFolderOnScreen() {
        // Rename stays in place: the folder on screen is the parent.
        assertEquals("", EntryRefresh.reloadAfterRenameOrMove(""))
        assertEquals("Notes", EntryRefresh.reloadAfterRenameOrMove("Notes"))
        assertEquals(
            EntryRefresh.parentOf("Notes/old.txt"),
            EntryRefresh.reloadAfterRenameOrMove(EntryRefresh.parentOf("Notes/old.txt")),
        )
    }

    @Test
    fun moveReloadsTheSourceFolderNotTheResultPath() {
        // The regression: loadDir(root, resultPath) loaded the moved item
        // itself, so the source folder never refreshed. The result of a
        // move into Notes is "Notes/a.txt"; the folder to reload is "".
        val resultPath = "Notes/a.txt"
        assertEquals("", EntryRefresh.reloadAfterRenameOrMove(""))
        assertEquals("Notes", EntryRefresh.parentOf(resultPath))
        // Moving out of a subfolder reloads that subfolder.
        assertEquals("Archive", EntryRefresh.reloadAfterRenameOrMove("Archive"))
    }

    @Test
    fun copyReloadsItsDestination() {
        assertEquals("", EntryRefresh.reloadAfterCopy(""))
        assertEquals("Notes", EntryRefresh.reloadAfterCopy("Notes"))
    }

    @Test
    fun deleteDropsTheRowAtOnceIncludingBeneathAFolder() {
        val rows = listOf("a.txt", "Notes", "Notes/b.txt", "Notes/sub/c.txt")
        assertEquals(
            listOf("a.txt", "Notes", "Notes/sub/c.txt"),
            EntryRefresh.visibleAfterDelete(rows, "Notes/b.txt"),
        )
        assertEquals(
            listOf("a.txt"),
            EntryRefresh.visibleAfterDelete(rows, "Notes"),
        )
        // Unrelated rows stay.
        assertTrue(EntryRefresh.visibleAfterDelete(rows, "missing.txt").size == 4)
    }

    @Test
    fun cachePathsRepointAcrossAFolderRename() {
        assertEquals(
            "Renamed/b.txt",
            EntryRefresh.repointedPath("Notes/b.txt", "Notes", "Renamed"),
        )
        assertEquals(
            "Renamed/sub/c.txt",
            EntryRefresh.repointedPath("Notes/sub/c.txt", "Notes", "Renamed"),
        )
        assertEquals(
            "Renamed/new.txt",
            EntryRefresh.repointedPath("Notes/old.txt", "Notes/old.txt", "Renamed/new.txt"),
        )
        // A sibling sharing a prefix must not be repointed.
        assertNull(EntryRefresh.repointedPath("Notes2/x.txt", "Notes", "Renamed"))
        assertNull(EntryRefresh.repointedPath("other.txt", "Notes", "Renamed"))
    }
}
