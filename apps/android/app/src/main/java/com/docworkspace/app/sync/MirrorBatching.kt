package com.docworkspace.app.sync

import com.docworkspace.app.net.EntryDto

/**
 * Groups only consecutive small files for one bounded content request. The
 * limits must match the host exactly; a large file simply occupies its own
 * position so small files after it can still form the next batch.
 */
object MirrorBatching {
    const val MAX_BATCH_FILES = 100
    const val MAX_BATCH_FILE_BYTES = 256L * 1024
    const val MAX_BATCH_TOTAL_BYTES = 4L * 1024 * 1024

    fun batchAt(files: List<EntryDto>, start: Int): List<EntryDto> {
        val first = files.getOrNull(start) ?: return emptyList()
        if (first.size > MAX_BATCH_FILE_BYTES) return listOf(first)
        val out = mutableListOf(first)
        var bytes = first.size.coerceAtLeast(0)
        var index = start + 1
        while (out.size < MAX_BATCH_FILES && index < files.size) {
            val next = files[index]
            if (next.size > MAX_BATCH_FILE_BYTES) break
            val nextBytes = next.size.coerceAtLeast(0)
            if (bytes + nextBytes > MAX_BATCH_TOTAL_BYTES) break
            out += next
            bytes += nextBytes
            index++
        }
        return out
    }
}
