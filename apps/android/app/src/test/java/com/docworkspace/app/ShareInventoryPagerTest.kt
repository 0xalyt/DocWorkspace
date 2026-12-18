package com.docworkspace.app

import com.docworkspace.app.net.AllFilesResponse
import com.docworkspace.app.net.EntryDto
import com.docworkspace.app.net.ShareInventoryPager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareInventoryPagerTest {
    private fun file(path: String, size: Long = 1) = EntryDto(relPath = path, name = path.substringAfterLast('/'), size = size)

    private fun page(
        files: List<EntryDto>,
        truncated: Boolean = false,
        hasMore: Boolean = false,
        nextAfter: String? = null,
    ) = AllFilesResponse(files, files.size, files.sumOf { it.size }, truncated, hasMore, nextAfter)

    @Test
    fun followsCursorUntilTheFinalPage() {
        val requested = mutableListOf<String?>()
        val result = ShareInventoryPager.collect { after ->
            requested += after
            when (after) {
                null -> page(listOf(file("a.txt", 2), file("b.txt", 3)), truncated = true, hasMore = true, nextAfter = "b.txt")
                "b.txt" -> page(listOf(file("c.txt", 4)))
                else -> error("unexpected cursor $after")
            }
        }

        assertEquals(listOf(null, "b.txt"), requested)
        assertEquals(listOf("a.txt", "b.txt", "c.txt"), result.files.map { it.relPath })
        assertEquals(3, result.total)
        assertEquals(9, result.totalBytes)
        assertFalse(result.truncated)
    }

    @Test
    fun legacyTruncatedHostStaysIncompleteWithoutLooping() {
        var calls = 0
        val result = ShareInventoryPager.collect {
            calls++
            page(listOf(file("a.txt")), truncated = true)
        }

        assertEquals(1, calls)
        assertTrue(result.truncated)
    }

    @Test
    fun missingOrRepeatedCursorDoesNotLoopForever() {
        val missing = ShareInventoryPager.collect {
            page(listOf(file("a.txt")), truncated = true, hasMore = true)
        }
        assertTrue(missing.truncated)

        var calls = 0
        val repeated = ShareInventoryPager.collect {
            calls++
            page(listOf(file("a.txt")), truncated = true, hasMore = true, nextAfter = if (calls == 1) "a.txt" else "a.txt")
        }
        assertTrue(repeated.truncated)
        assertTrue(calls <= 2)
    }
}
