package com.docworkspace.app.core

/**
 * Storage decisions in one place: what may be downloaded, what may be
 * evicted, and what must never be evicted. Pinned (offline-prepared) content,
 * documents with unsynced edits and anything referenced by an outbox op are
 * always protected.
 */
object StoragePolicy {

    /** Room journal + working copies always need headroom. */
    const val JOURNAL_RESERVE_BYTES: Long = 8L * 1024 * 1024
    const val DEFAULT_QUOTA_BYTES: Long = 512L * 1024 * 1024

    data class PrepareCheck(val allowed: Boolean, val reason: String?)

    fun canPrepare(
        fileSize: Long,
        usedBytes: Long,
        quotaBytes: Long,
        freeDiskBytes: Long,
    ): PrepareCheck {
        if (fileSize < 0) return PrepareCheck(false, "Unknown file size")
        val afterQuota = usedBytes + fileSize
        if (afterQuota > quotaBytes) {
            val over = afterQuota - quotaBytes
            return PrepareCheck(false, "Needs ${formatBytes(over)} more space in your storage limit")
        }
        val required = fileSize + JOURNAL_RESERVE_BYTES
        if (freeDiskBytes < required) {
            return PrepareCheck(false, "Device storage is too low. Free up ${formatBytes(required - freeDiskBytes)}.")
        }
        return PrepareCheck(true, null)
    }

    data class EvictionCandidate(val fileId: String, val size: Long, val lastAccess: Long)

    /**
     * Least-recently-used candidates that are safe to remove. Callers pass only
     * removable entries (never pinned, never draft-backed, never queued).
     */
    fun evictionPlan(candidates: List<EvictionCandidate>, neededBytes: Long): List<EvictionCandidate> {
        var freed = 0L
        val plan = mutableListOf<EvictionCandidate>()
        for (candidate in candidates.sortedBy { it.lastAccess }) {
            if (freed >= neededBytes) break
            plan += candidate
            freed += candidate.size
        }
        return plan
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB")
        var value = bytes.toDouble() / 1024
        var unit = 0
        while (value >= 1024 && unit < units.size - 1) {
            value /= 1024
            unit++
        }
        if (value < 10) return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
        // Above 10, whole units are calmer for exact values, but discarding a
        // half megabyte/gigabyte can make two different byte counts look the
        // same. Keep one honest decimal when it carries information.
        val tenth = kotlin.math.round(value * 10) / 10
        return if (tenth % 1.0 == 0.0) {
            "${tenth.toLong()} ${units[unit]}"
        } else {
            String.format(java.util.Locale.US, "%.1f %s", tenth, units[unit])
        }
    }
}
