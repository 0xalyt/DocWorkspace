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

    const val MAX_ENTRY_TEXT_BYTES = 512 * 1024L
    const val MAX_ENTRY_SIZE_BYTES = 64 * 1024 * 1024L
    private const val BOMB_RATIO = 100L
    private const val BOMB_FLOOR_BYTES = 1024 * 1024L

    data class EntryText(
        val text: String,
        val size: Long,
        val truncated: Boolean,
    )

    /**
     * Read one entry's text from a local archive, with the same caps and bomb
     * guards as the host. Presentation data only: bytes are decompressed into
     * memory, never written anywhere. Null when the archive or entry cannot be
     * read; "too_large" is reported by the caller comparing [Entry.size]
     * against [MAX_ENTRY_SIZE_BYTES] before asking.
     */
    fun readEntryText(file: File, path: String): EntryText? = try {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry(path) ?: return null
            if (entry.isDirectory) return null
            if (entry.size > MAX_ENTRY_SIZE_BYTES) return null
            val compressed = entry.compressedSize
            if (entry.size > BOMB_FLOOR_BYTES && compressed > 0 && entry.size / compressed.coerceAtLeast(1) > BOMB_RATIO) {
                return null
            }
            zip.getInputStream(entry).use { stream ->
                // Manual bounded read: readNBytes is not in the desugared
                // library surface everywhere this runs.
                val cap = (MAX_ENTRY_TEXT_BYTES + 1).toInt()
                val buffer = java.io.ByteArrayOutputStream(cap.coerceAtMost(1 shl 20))
                val chunk = ByteArray(16 * 1024)
                var remaining = cap
                while (remaining > 0) {
                    val read = stream.read(chunk, 0, minOf(chunk.size, remaining))
                    if (read < 0) break
                    buffer.write(chunk, 0, read)
                    remaining -= read
                }
                val bytes = buffer.toByteArray()
                val truncated = bytes.size.toLong() > MAX_ENTRY_TEXT_BYTES
                val shown = if (truncated) bytes.copyOf(MAX_ENTRY_TEXT_BYTES.toInt()) else bytes
                EntryText(
                    text = String(shown, Charsets.UTF_8),
                    size = entry.size,
                    truncated = truncated,
                )
            }
        }
    } catch (_: Exception) {
        null
    }
}
