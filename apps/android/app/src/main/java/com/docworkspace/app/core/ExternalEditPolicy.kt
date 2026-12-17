package com.docworkspace.app.core

/** Truthful boundaries for write-back through another Android application. */
object ExternalEditPolicy {
    /** The existing binary single-request ceiling; larger replace uploads need the resumable-replace protocol. */
    const val MAX_WRITE_BACK_BYTES: Long = ImportPlan.SINGLE_REQUEST_MAX_BYTES

    const val STATE_OPEN = "OPEN"
    const val STATE_CHANGED = "CHANGED"
    const val STATE_MISSING = "MISSING"

    /** Text belongs in the journal-first editor; opaque formats are the external-edit case. */
    fun canWriteBack(capability: String, size: Long): Boolean =
        !Capabilities.isText(capability) && size >= 0 && size <= MAX_WRITE_BACK_BYTES

    fun state(stagingExists: Boolean, originalSha256: String, lastSha256: String): String = when {
        !stagingExists -> STATE_MISSING
        !lastSha256.equals(originalSha256, ignoreCase = true) -> STATE_CHANGED
        else -> STATE_OPEN
    }

    fun changed(state: String): Boolean = state == STATE_CHANGED
}
