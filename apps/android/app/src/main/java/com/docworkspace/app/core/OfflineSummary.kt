package com.docworkspace.app.core

/** User-facing summary of bytes present locally; pinned protection is separate from cache presence. */
object OfflineSummary {
    data class PendingSummary(val waiting: Int, val attention: Int)

    /** Active outbox work is waiting; failed or unconfirmed rows need attention instead. */
    fun pendingSummary(states: List<String>): PendingSummary {
        val waiting = states.count { it == "QUEUED" || it == "SYNCING" || it == "ACKNOWLEDGED" }
        return PendingSummary(waiting = waiting, attention = states.size - waiting)
    }

    fun pendingTitle(summary: PendingSummary): String {
        val waiting = count(summary.waiting, "change", "changes")
        val attention = count(summary.attention, "change", "changes")
        return when {
            summary.waiting > 0 && summary.attention > 0 -> "$waiting waiting · $attention need attention"
            summary.waiting > 0 -> "$waiting waiting for your PC"
            else -> "$attention need attention"
        }
    }

    fun subtitle(pinnedCount: Int, totalCount: Int, totalBytes: Long): String {
        if (totalCount <= 0) return "Nothing kept on this phone yet"
        val bytes = StoragePolicy.formatBytes(totalBytes)
        val copies = count(totalCount, "copy", "copies")
        return if (pinnedCount <= 0) {
            "No files kept offline · $copies · $bytes on this phone"
        } else {
            "${count(pinnedCount, "copy", "copies")} kept offline · $copies · $bytes on this phone"
        }
    }

    private fun count(value: Int, singular: String, plural: String): String =
        if (value == 1) "1 $singular" else "$value $plural"
}
