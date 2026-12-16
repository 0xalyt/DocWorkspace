package com.docworkspace.app.core

import com.docworkspace.app.core.SyncRetry.MAX_AUTO_ATTEMPTS

/**
 * The client state machine from the architecture doc. The single rule that
 * matters: HOST_COMMITTED is never shown as "saved on PC" until the host's
 * revision has been read back and reconciled locally.
 *
 * Every state below is derived from a stored fact — an outbox row, a draft
 * file, a conflict row, the pause preference — never from a spinner timer.
 */
enum class DocState {
    REMOTE,
    CACHED,
    OFFLINE_PREPARED,
    SAVED_LOCALLY,
    WAITING_TO_SYNC,
    SYNCING,
    HOST_COMMITTED_PENDING_RECONCILE,
    RECONCILED_WITH_HOST,
    /** Sync paused by the user; local work is safe and simply not being sent. */
    PAUSED,
    CONFLICT,
    /** Sent, no readable answer yet, and still inside the retry budget. */
    UNKNOWN_OUTCOME,
    /** The host cannot prove the outcome, or retries have been exhausted. */
    RECOVERY_REQUIRED,
    /** The host rejected the edit, or the operation needs a decision. */
    ATTENTION_REQUIRED,
    DELETED,
    /** Retained for read/fetch errors that are not about a queued operation. */
    ERROR,
}

enum class OutboxState { QUEUED, SYNCING, ACKNOWLEDGED, UNKNOWN, FAILED }

data class DocSignals(
    val hasLocalContent: Boolean = false,
    val offlinePrepared: Boolean = false,
    val hasUnsyncedDraft: Boolean = false,
    /** Host accepted local bytes for the current revision (reconciled). */
    val hostAcknowledged: Boolean = false,
    val outbox: OutboxState? = null,
    /** Attempts recorded on the active outbox row, for the retry budget. */
    val attempts: Int = 0,
    val hasOpenConflict: Boolean = false,
    val hostDeleted: Boolean = false,
    /** The user paused automatic sync in Settings. */
    val syncPaused: Boolean = false,
)

object DocumentStateResolver {

    fun resolve(signals: DocSignals): DocState {
        if (signals.hostDeleted) return DocState.DELETED
        if (signals.hasOpenConflict) return DocState.CONFLICT
        when (signals.outbox) {
            OutboxState.UNKNOWN ->
                return if (signals.attempts >= MAX_AUTO_ATTEMPTS) {
                    DocState.RECOVERY_REQUIRED
                } else {
                    DocState.UNKNOWN_OUTCOME
                }
            OutboxState.FAILED -> return DocState.ATTENTION_REQUIRED
            OutboxState.SYNCING -> return DocState.SYNCING
            OutboxState.ACKNOWLEDGED -> return DocState.HOST_COMMITTED_PENDING_RECONCILE
            OutboxState.QUEUED -> {
                if (signals.syncPaused) return DocState.PAUSED
                return DocState.WAITING_TO_SYNC
            }
            null -> Unit
        }
        // A local draft is safe either way; when sync is paused the honest word
        // is "paused", not "saved on device" as if sending were imminent.
        if (signals.syncPaused && signals.hasUnsyncedDraft) return DocState.PAUSED
        if (signals.hasUnsyncedDraft) return DocState.SAVED_LOCALLY
        if (signals.hostAcknowledged) return DocState.RECONCILED_WITH_HOST
        if (signals.offlinePrepared) return DocState.OFFLINE_PREPARED
        if (signals.hasLocalContent) return DocState.CACHED
        return DocState.REMOTE
    }

    /** The only state allowed to claim the PC has the bytes. */
    fun isSavedOnHost(state: DocState): Boolean = state == DocState.RECONCILED_WITH_HOST

    /**
     * True when the state represents local work or an outcome that may still
     * need Windows. Storage-only states such as OFFLINE_PREPARED are durable
     * copies, not unsent edits, and must not invite a meaningless send.
     */
    fun mayNeedHostAction(state: DocState): Boolean = when (state) {
        DocState.SAVED_LOCALLY,
        DocState.WAITING_TO_SYNC,
        DocState.SYNCING,
        DocState.HOST_COMMITTED_PENDING_RECONCILE,
        DocState.PAUSED,
        DocState.CONFLICT,
        DocState.UNKNOWN_OUTCOME,
        DocState.RECOVERY_REQUIRED,
        DocState.ATTENTION_REQUIRED -> true
        else -> false
    }

    fun label(state: DocState): String = when (state) {
        DocState.REMOTE -> "On Windows only"
        DocState.CACHED -> "Cached copy"
        DocState.OFFLINE_PREPARED -> "Offline ready"
        DocState.SAVED_LOCALLY -> "Saved on this phone"
        DocState.WAITING_TO_SYNC -> "Waiting for Windows"
        DocState.SYNCING -> "Saving to Windows…"
        DocState.HOST_COMMITTED_PENDING_RECONCILE -> "Saving to Windows…"
        DocState.RECONCILED_WITH_HOST -> "Saved to Windows"
        DocState.PAUSED -> "Sync paused"
        DocState.CONFLICT -> "Needs a decision"
        DocState.UNKNOWN_OUTCOME -> "Checking with Windows"
        DocState.RECOVERY_REQUIRED -> "Recovery required"
        DocState.ATTENTION_REQUIRED -> "Needs attention"
        DocState.DELETED -> "Removed from Windows"
        DocState.ERROR -> "Sync error"
    }

    fun tone(state: DocState): Tone = when (state) {
        DocState.RECONCILED_WITH_HOST -> Tone.SUCCESS
        DocState.CONFLICT, DocState.UNKNOWN_OUTCOME, DocState.RECOVERY_REQUIRED,
        DocState.ATTENTION_REQUIRED, DocState.ERROR -> Tone.DANGER
        DocState.SAVED_LOCALLY, DocState.WAITING_TO_SYNC, DocState.SYNCING,
        DocState.HOST_COMMITTED_PENDING_RECONCILE -> Tone.WARNING
        DocState.PAUSED, DocState.REMOTE, DocState.DELETED -> Tone.MUTED
        DocState.OFFLINE_PREPARED, DocState.CACHED -> Tone.INFO
    }
}

enum class Tone { MUTED, INFO, WARNING, SUCCESS, DANGER }
