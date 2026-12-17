package com.docworkspace.app.data

import java.util.concurrent.ConcurrentHashMap

/**
 * Process-local proof that the current cache revision came from this phone's
 * own reconciled operation. It exists only to correct a still-open editor's
 * stale remembered base; after process death the editor reloads the cache
 * revision directly, so persistence would add no safety.
 */
object LocalCommitTracker {
    private val revisions = ConcurrentHashMap<String, Long>()

    fun record(fileId: String, rev: Long) {
        if (rev <= 0) return
        revisions.merge(fileId, rev) { old, new -> maxOf(old, new) }
    }

    fun current(fileId: String): Long? = revisions[fileId]
}
