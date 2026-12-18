package com.docworkspace.app.core

import java.io.File

/** Disk layout and bounded retention for derived image thumbnails. */
object ThumbnailCache {
    const val MAX_BYTES: Long = 24L * 1024 * 1024

    fun fileName(fileId: String, rev: Long): String {
        val safeId = fileId.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("")
        return "t-$safeId-r$rev.jpg"
    }

    /** Removes least-recently-used thumbnails until the directory is within budget. */
    fun prune(dir: File, maxBytes: Long = MAX_BYTES, nowMs: Long = System.currentTimeMillis()): Int {
        // A process death can interrupt a download after its unique staging file
        // was written but before atomic promotion. Staging is never evidence, so
        // old fragments are safe to remove; ten minutes is far beyond a small
        // preview transfer and avoids deleting an actively written file.
        dir.listFiles { file ->
            file.isFile && file.name.contains(".tmp") && file.lastModified() < nowMs - 10 * 60_000
        }?.forEach { it.delete() }
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".jpg") }
            ?.sortedBy { it.lastModified() }
            ?: return 0
        var total = files.sumOf { it.length().coerceAtLeast(0) }
        var removed = 0
        for (file in files) {
            if (total <= maxBytes) break
            // A file whose timestamp is in the future is treated as newest; clock
            // skew must not make corrupted time evidence delete everything else.
            if (file.lastModified() > nowMs + 60_000) continue
            val length = file.length().coerceAtLeast(0)
            if (file.delete()) {
                total -= length
                removed += 1
            }
        }
        return removed
    }
}
