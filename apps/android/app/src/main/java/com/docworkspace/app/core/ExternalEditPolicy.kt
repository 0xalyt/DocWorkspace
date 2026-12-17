package com.docworkspace.app.core

/** Truthful boundaries for write-back through another Android application. */
object ExternalEditPolicy {
    const val STATE_OPEN = "OPEN"
    const val STATE_CHANGED = "CHANGED"
    const val STATE_MISSING = "MISSING"

    /** Text belongs in the journal-first editor; opaque formats use resumable external-edit write-back. */
    fun canWriteBack(capability: String, size: Long): Boolean =
        !Capabilities.isText(capability) && size >= 0

    fun state(stagingExists: Boolean, originalSha256: String, lastSha256: String): String = when {
        !stagingExists -> STATE_MISSING
        !lastSha256.equals(originalSha256, ignoreCase = true) -> STATE_CHANGED
        else -> STATE_OPEN
    }

    fun changed(state: String): Boolean = state == STATE_CHANGED
}
