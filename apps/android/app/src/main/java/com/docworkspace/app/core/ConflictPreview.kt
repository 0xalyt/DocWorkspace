package com.docworkspace.app.core

/**
 * Windows into conflicting versions that show the difference, not the shared
 * beginning. A conflict preview exists to help a person decide which version
 * to keep; a preview of the common prefix — identical in both panels —
 * carries no information for that decision.
 */
object ConflictPreview {

    /**
     * A window of [text] centred on the first line where [text] and [other]
     * diverge. Falls back to the head when the texts are identical or the
     * whole text fits. Leading and trailing ellipsis mark a window cut away
     * from the edges.
     */
    fun aroundFirstDifference(text: String, other: String, maxChars: Int = 1200): String {
        if (text.length <= maxChars) return text

        val common = commonPrefixLength(text, other)
        if (common >= text.length && common >= other.length) {
            // Identical content: the head is as honest as anything.
            return text.take(maxChars)
        }

        // Step back to the start of the line that holds the divergence,
        // then one more line of context when there is one.
        var lineStart = text.lastIndexOf('\n', (common - 1).coerceAtLeast(0))
        if (lineStart > 0) {
            val prev = text.lastIndexOf('\n', lineStart - 1)
            if (prev >= 0) lineStart = prev
        }
        val start = if (lineStart < 0) 0 else lineStart + 1

        // If the divergence sits comfortably inside a head window, no window
        // is needed at all.
        if (start + maxChars >= text.length && start == 0) return text

        val end = (start + maxChars).coerceAtMost(text.length)
        val window = text.substring(start, end)
        val head = if (start > 0) "…\n" else ""
        val tail = if (end < text.length) "\n…" else ""
        return head + window + tail
    }

    private fun commonPrefixLength(a: String, b: String): Int {
        val limit = minOf(a.length, b.length)
        var i = 0
        while (i < limit && a[i] == b[i]) i++
        return i
    }
}
