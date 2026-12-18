package com.docworkspace.app

import com.docworkspace.app.net.EntryDto
import com.docworkspace.app.sync.MirrorBatching
import org.junit.Assert.assertEquals
import org.junit.Test

class MirrorBatchingTest {
    private fun file(path: String, size: Long) = EntryDto(relPath = path, name = path, size = size)

    @Test
    fun groupsConsecutiveSmallFilesWithinCountAndBytes() {
        val files = (0 until MirrorBatching.MAX_BATCH_FILES + 2).map { file("f$it.txt", 10) }
        val batch = MirrorBatching.batchAt(files, 0)
        assertEquals(MirrorBatching.MAX_BATCH_FILES, batch.size)
        assertEquals(files.first().relPath, batch.first().relPath)
    }

    @Test
    fun largeFileFormsItsOwnPositionAndStopsABatch() {
        val files = listOf(
            file("small.txt", 10),
            file("large.bin", MirrorBatching.MAX_BATCH_FILE_BYTES + 1),
            file("after.txt", 10),
        )
        assertEquals(listOf("small.txt"), MirrorBatching.batchAt(files, 0).map { it.relPath })
        assertEquals(listOf("large.bin"), MirrorBatching.batchAt(files, 1).map { it.relPath })
        assertEquals(listOf("after.txt"), MirrorBatching.batchAt(files, 2).map { it.relPath })
    }

    @Test
    fun totalPayloadBoundSplitsABatch() {
        val each = 200L * 1024
        val files = (0..20).map { file("f$it.bin", each) }
        val batch = MirrorBatching.batchAt(files, 0)
        assertEquals(20, batch.size)
    }
}
