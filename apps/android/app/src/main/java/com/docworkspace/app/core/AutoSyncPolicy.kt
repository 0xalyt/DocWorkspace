package com.docworkspace.app.core

/** Foreground editor autosend cadence and eligibility. */
object AutoSyncPolicy {
    /** Long enough to batch a pause in typing, short enough to feel like autosave. */
    const val IDLE_MS = 1_800L

    /** A committed operation is still crossing the outcome boundary and must not be interrupted. */
    fun isInFlight(state: DocState): Boolean =
        state == DocState.SYNCING || state == DocState.HOST_COMMITTED_PENDING_RECONCILE

    /** Durable state proves there is local work whose next step is an ordinary push. */
    fun hasUnsentWork(state: DocState): Boolean =
        state == DocState.SAVED_LOCALLY || state == DocState.WAITING_TO_SYNC

    /**
     * Attention, conflicts, unknown outcomes, deletion and a user pause keep
     * their explicit surfaces; quiet autosend must not trample them.
     */
    fun shouldSend(connected: Boolean, syncPaused: Boolean, state: DocState): Boolean =
        connected && !syncPaused && hasUnsentWork(state)
}
