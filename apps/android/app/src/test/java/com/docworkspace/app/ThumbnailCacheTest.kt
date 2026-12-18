package com.docworkspace.app

import com.docworkspace.app.core.ThumbnailCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ThumbnailCacheTest {
    @Test
    fun fileNamesAreRevisionScopedAndFilesystemSafe() {
        assertEquals(
            "t-01abc-def-r12-e192.jpg",
            ThumbnailCache.fileName("01abc-def", 12),
        )
        assertEquals(
            "t-a_b_c-r3-e192.jpg",
            ThumbnailCache.fileName("a/b\\c", 3),
        )
    }

    @Test
    fun fileNamesSeparateLargePreviewsFromRowThumbnails() {
        assertEquals(
            "t-01abc-def-r12-e1280.jpg",
            ThumbnailCache.fileName("01abc-def", 12, ThumbnailCache.VIEWER_EDGE),
        )
        assertTrue(ThumbnailCache.maxTransferBytes(ThumbnailCache.VIEWER_EDGE) > ThumbnailCache.maxTransferBytes(ThumbnailCache.ROW_EDGE))
    }

    @Test
    fun pruneDeletesOldestUntilWithinBudget() {
        val dir = Files.createTempDirectory("thumb-cache-test").toFile()
        val oldest = File(dir, "a.jpg").apply { writeBytes(ByteArray(300)); setLastModified(1000) }
        val middle = File(dir, "b.jpg").apply { writeBytes(ByteArray(300)); setLastModified(2000) }
        val newest = File(dir, "c.jpg").apply { writeBytes(ByteArray(300)); setLastModified(3000) }

        val removed = ThumbnailCache.prune(dir, maxBytes = 700, nowMs = 4000)

        assertEquals(1, removed)
        assertFalse(oldest.exists())
        assertTrue(middle.exists())
        assertTrue(newest.exists())
        dir.deleteRecursively()
    }

    @Test
    fun pruneRemovesOnlyStaleStagingFragments() {
        val dir = Files.createTempDirectory("thumb-staging-test").toFile()
        val stale = File(dir, "old.jpg.random.tmp").apply { writeBytes(ByteArray(10)); setLastModified(1000) }
        val active = File(dir, "new.jpg.random.tmp").apply { writeBytes(ByteArray(10)); setLastModified(699_000) }

        ThumbnailCache.prune(dir, maxBytes = 1_000, nowMs = 700_000)

        assertFalse(stale.exists())
        assertTrue(active.exists())
        dir.deleteRecursively()
    }

}
