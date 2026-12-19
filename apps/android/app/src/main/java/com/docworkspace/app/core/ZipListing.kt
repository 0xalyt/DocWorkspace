package com.docworkspace.app.core

import java.io.File
import java.util.zip.ZipFile

/**
 * Read-only listing of a zip archive's contents. Same rule as the host side:
 * names and sizes as the archive itself records them, never extraction — the
 * contents stay presentation data and the original bytes stay the document.
 */
object ZipListing {
    const val MAX_LISTED_ENTRIES = 5_000

    data class Entry(val path: String, val size: Long, val isDir: Boolean)

    data class Listing(
        val entries: List<Entry>,
        val entryCount: Int,
        val shortened: Boolean,
        val totalSize: Long,
    )

    /** Null when the file is damaged or is not really a zip archive. */
    fun list(file: File): Listing? = try {
        ZipFile(file).use { zip ->
            val all = zip.entries().toList()
            var totalSize = 0L
            val listed = ArrayList<Entry>(minOf(all.size, MAX_LISTED_ENTRIES))
            all.forEachIndexed { index, entry ->
                totalSize = (totalSize + entry.size).coerceAtLeast(0)
                if (index < MAX_LISTED_ENTRIES) {
                    listed.add(Entry(entry.name, entry.size, entry.isDirectory))
                }
            }
            Listing(
                entries = listed,
                entryCount = all.size,
                shortened = all.size > MAX_LISTED_ENTRIES,
                totalSize = totalSize,
            )
        }
    } catch (_: Exception) {
        null
    }
}
