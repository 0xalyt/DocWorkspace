package com.docworkspace.app.core

/** Plain-English recency evidence for a connection fact that may be stale. */
object ContactRecency {
    fun label(atMs: Long?, nowMs: Long): String? {
        val at = atMs ?: return null
        if (at <= 0 || nowMs < at) return null
        val minutes = (nowMs - at) / 60_000L
        return when {
            minutes < 1 -> "Last connected just now."
            minutes == 1L -> "Last connected 1 minute ago."
            minutes < 60 -> "Last connected $minutes minutes ago."
            minutes < 120 -> "Last connected about 1 hour ago."
            minutes < 48 * 60 -> "Last connected about ${minutes / 60} hours ago."
            minutes < 7 * 24 * 60 -> "Last connected ${minutes / (24 * 60)} days ago."
            else -> "Last connected over a week ago."
        }
    }
}
