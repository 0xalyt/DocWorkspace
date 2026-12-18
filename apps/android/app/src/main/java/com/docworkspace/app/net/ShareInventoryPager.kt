package com.docworkspace.app.net

/**
 * Follows the host's path cursor until a whole-share inventory is complete.
 * The cursor is part of correctness, not a performance trick: offsets could
 * skip or repeat files when the PC index changes during a long inventory.
 * Older hosts do not send `has_more`; their first truncated page is still
 * reported honestly as incomplete instead of looping forever.
 */
object ShareInventoryPager {
    // 5,000 files per host page. One thousand pages is five million files;
    // reaching it means the peer is not making cursor progress, not that a
    // real workspace should be silently cut off.
    const val MAX_PAGES = 1_000

    fun collect(fetchPage: (String?) -> AllFilesResponse): AllFilesResponse {
        val files = mutableListOf<EntryDto>()
        var after: String? = null
        repeat(MAX_PAGES) {
            val page = fetchPage(after)
            files += page.files
            if (!page.hasMore) {
                return finish(files, truncated = page.truncated)
            }
            val next = page.nextAfter
            if (next.isNullOrBlank() || next == after) {
                return finish(files, truncated = true)
            }
            after = next
        }
        return finish(files, truncated = true)
    }

    private fun finish(files: List<EntryDto>, truncated: Boolean): AllFilesResponse =
        AllFilesResponse(
            filesRaw = files,
            total = files.size,
            totalBytes = files.sumOf { it.size.coerceAtLeast(0) },
            truncated = truncated,
        )
}
