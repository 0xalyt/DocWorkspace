package com.docworkspace.app.core

/** User-facing summary of bytes present locally; pinned protection is separate from cache presence. */
object OfflineSummary {
    data class PendingOperation(val state: String, val detail: String?)

    data class PendingSummary(val waiting: Int, val decisions: Int, val failures: Int) {
        val attention: Int get() = decisions + failures
    }

    /**
     * Active outbox work is waiting. Conflict markers are decisions already
     * represented in Review; other failed or unconfirmed rows are sync failures.
     * Keeping those meanings separate prevents one total from looking like a
     * different count farther down the screen.
     */
    fun pendingSummary(operations: List<PendingOperation>): PendingSummary {
        val waiting = operations.count {
            it.state == "QUEUED" || it.state == "SYNCING" || it.state == "ACKNOWLEDGED"
        }
        val decisions = operations.count {
            HomeAttentionPolicy.isConflictMarker(it.state, it.detail)
        }
        return PendingSummary(
            waiting = waiting,
            decisions = decisions,
            failures = operations.size - waiting - decisions,
        )
    }

    fun pendingTitle(summary: PendingSummary): String {
        val waiting = count(summary.waiting, "change", "changes")
        val attention = count(summary.attention, "change", "changes")
        val attentionVerb = if (summary.attention == 1) "needs" else "need"
        return when {
            summary.waiting > 0 && summary.attention > 0 -> "$waiting waiting · $attention $attentionVerb attention"
            summary.waiting > 0 -> "$waiting waiting for your PC"
            else -> "$attention $attentionVerb attention"
        }
    }

    /** Explain the attention total in the same units the person can act on. */
    fun pendingAttentionBody(summary: PendingSummary): String {
        val decisionText = count(summary.decisions, "conflict", "conflicts")
        val decisionVerb = if (summary.decisions == 1) "is" else "are"
        val failureText = count(summary.failures, "change", "changes")
        return when {
            summary.decisions > 0 && summary.failures > 0 ->
                "$decisionText $decisionVerb waiting for your decision. $failureText could not be sent."
            summary.decisions > 0 ->
                "$decisionText $decisionVerb waiting for your decision."
            summary.failures > 0 ->
                "$failureText could not be sent."
            else -> "Saved here first. Nothing is lost if the PC stays away."
        }
    }

    fun subtitle(pinnedCount: Int, totalCount: Int, totalBytes: Long): String {
        if (totalCount <= 0) return "Nothing kept on this phone yet"
        val bytes = StoragePolicy.formatBytes(totalBytes)
        val cachedCount = (totalCount - pinnedCount).coerceAtLeast(0)
        val cached = count(cachedCount, "cached copy", "cached copies")
        return when {
            pinnedCount <= 0 -> "$cached · $bytes on this phone"
            cachedCount <= 0 ->
                "${count(pinnedCount, "copy", "copies")} kept offline · $bytes on this phone"
            else ->
                "${count(pinnedCount, "copy", "copies")} kept offline · $cached · $bytes on this phone"
        }
    }

    private fun count(value: Int, singular: String, plural: String): String {
        val formatted = CountFormat.grouped(value.toLong())
        return if (value == 1) "1 $singular" else "$formatted $plural"
    }
}
