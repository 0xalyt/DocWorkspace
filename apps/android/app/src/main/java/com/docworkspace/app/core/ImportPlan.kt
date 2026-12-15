package com.docworkspace.app.core

/**
 * Limits and validation for importing phone files into a PC folder. The first
 * implementation uses the existing single-request create operation, so the cap
 * is lower than the host's raw 64 MiB transfer ceiling: base64 and JSON travel
 * inside that same request-body limit.
 */
object ImportPlan {
    const val MAX_IMPORT_BYTES: Long = 40L * 1024L * 1024L
    const val MAX_IMPORT_LABEL: String = "40 MB"

    fun problemFor(name: String, sizeBytes: Long?): String? {
        NewItemName.problem(name, false)?.let { return it }
        if ((sizeBytes ?: 0L) > MAX_IMPORT_BYTES) {
            return "Larger than $MAX_IMPORT_LABEL. Large-file import needs resumable upload, which is not built yet."
        }
        return null
    }

    /** Windows treats names case-insensitively, so duplicates in one batch would collide. */
    fun duplicateNames(names: List<String>): Set<String> {
        val seen = mutableSetOf<String>()
        val duplicates = mutableSetOf<String>()
        for (name in names) {
            val key = name.trim().lowercase()
            if (!seen.add(key)) duplicates += key
        }
        return duplicates
    }
}
