package com.docworkspace.app.core

/**
 * Validation for importing phone files into a PC folder. Binary size is not a
 * name-validation concern: large files use the resumable upload protocol, and
 * storage policy decides whether this phone can stage them.
 */
object ImportPlan {
    /** Small imports can still use the legacy single-request create path. */
    const val SINGLE_REQUEST_MAX_BYTES: Long = 40L * 1024L * 1024L

    fun problemFor(name: String, @Suppress("UNUSED_PARAMETER") sizeBytes: Long?): String? {
        NewItemName.problem(name, false)?.let { return it }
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
