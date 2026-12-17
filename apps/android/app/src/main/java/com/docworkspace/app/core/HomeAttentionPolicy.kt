package com.docworkspace.app.core

/** Which outbox rows deserve a separate Home failure row. */
object HomeAttentionPolicy {
    const val CONFLICT_MARKER_DETAIL = "conflict awaiting resolution"

    /** Conflict markers are represented by the conflict count/review flow, not as a second failure. */
    fun isConflictMarker(state: String, detail: String?): Boolean =
        state == "FAILED" && detail == CONFLICT_MARKER_DETAIL

    fun isIndependentFailure(state: String, detail: String?): Boolean =
        (state == "FAILED" || state == "UNKNOWN") && !isConflictMarker(state, detail)
}
