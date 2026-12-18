package com.docworkspace.app.core

import com.docworkspace.app.net.FolderStatsDto

/** Plain-language folder statistics that never present a partial count as complete. */
object FolderStatsFormat {
    fun summary(stats: FolderStatsDto): String {
        val parts = mutableListOf<String>()
        if (stats.fileCount > 0) parts += count(stats.fileCount, "file")
        if (stats.folderCount > 0) parts += count(stats.folderCount, "folder")
        val contents = when {
            parts.isNotEmpty() -> (if (stats.complete) "" else "At least ") + parts.joinToString(" · ")
            stats.complete -> "no files or folders"
            else -> "contents not fully counted"
        }
        val details = mutableListOf(contents, StoragePolicy.formatBytes(stats.totalBytes))
        if (stats.linkCount > 0) details += count(stats.linkCount, "link") + " not counted"
        if (stats.notCountedCount > 0) details += count(stats.notCountedCount, "item") + " could not be counted"
        return details.joinToString(" · ")
    }

    private fun count(value: Long, noun: String): String =
        "$value $noun${if (value == 1L) "" else "s"}"
}
