package com.docworkspace.app

import com.docworkspace.app.core.ShareSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareSearchTest {
    private fun doc(name: String, path: String = name, mtime: Long = 0) =
        ShareSearch.Document(name = name, relPath = path, size = 12, mtime = mtime)

    @Test
    fun nameMatchesRankBeforePathMatches() {
        val result = ShareSearch.search(
            listOf(
                doc("notes.txt", "misc/notes.txt", mtime = 10),
                doc("budget.xlsx", "finance/budget.xlsx", mtime = 20),
                doc("finance-plan.md", "plans/finance-plan.md", mtime = 5),
            ),
            "finance",
        )
        assertEquals(listOf("finance-plan.md", "budget.xlsx"), result.documents.map { it.name })
        assertEquals(2, result.totalMatches)
        assertFalse(result.capped)
    }

    @Test
    fun searchIsCaseInsensitiveAndMatchesWorkspacePath() {
        val result = ShareSearch.search(
            listOf(doc("Photo.JPG", "Trips/2026/Photo.JPG")),
            "trips/2026",
        )
        assertEquals(1, result.totalMatches)
    }

    @Test
    fun boundedResultsSayTheyAreCapped() {
        val result = ShareSearch.search(
            (1..8).map { doc("note-$it.txt", mtime = it.toLong()) },
            "note",
            limit = 3,
        )
        assertEquals(3, result.documents.size)
        assertEquals(8, result.totalMatches)
        assertTrue(result.capped)
    }

    @Test
    fun blankQueryHasNoMatches() {
        val result = ShareSearch.search(listOf(doc("a.txt")), "   ")
        assertEquals(0, result.totalMatches)
        assertTrue(result.documents.isEmpty())
    }
}
