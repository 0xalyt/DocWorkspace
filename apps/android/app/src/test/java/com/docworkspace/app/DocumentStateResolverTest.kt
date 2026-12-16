package com.docworkspace.app

import com.docworkspace.app.core.DocSignals
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.DocumentStateResolver
import com.docworkspace.app.core.OutboxState
import com.docworkspace.app.core.SyncRetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule under test: "saved on PC" is only ever shown after the host
 * revision has been reconciled locally.
 */
class DocumentStateResolverTest {

    @Test
    fun hostCommittedButNotReconciledIsNotSavedOnPc() {
        val state = DocumentStateResolver.resolve(
            DocSignals(hasLocalContent = true, outbox = OutboxState.ACKNOWLEDGED),
        )
        assertEquals(DocState.HOST_COMMITTED_PENDING_RECONCILE, state)
        assertFalse(DocumentStateResolver.isSavedOnHost(state))
        assertEquals("Saving to Windows…", DocumentStateResolver.label(state))
    }

    @Test
    fun onlyReconciledStateClaimsSavedOnPc() {
        val state = DocumentStateResolver.resolve(
            DocSignals(hasLocalContent = true, hostAcknowledged = true),
        )
        assertEquals(DocState.RECONCILED_WITH_HOST, state)
        assertTrue(DocumentStateResolver.isSavedOnHost(state))
        assertEquals("Saved to Windows", DocumentStateResolver.label(state))
    }

    @Test
    fun conflictWinsOverEverythingElse() {
        val state = DocumentStateResolver.resolve(
            DocSignals(
                hasLocalContent = true,
                hasOpenConflict = true,
                hostAcknowledged = true,
                outbox = OutboxState.ACKNOWLEDGED,
            ),
        )
        assertEquals(DocState.CONFLICT, state)
        assertFalse(DocumentStateResolver.isSavedOnHost(state))
    }

    @Test
    fun unsyncedDraftIsSavedOnDeviceOnly() {
        val state = DocumentStateResolver.resolve(DocSignals(hasLocalContent = true, hasUnsyncedDraft = true))
        assertEquals(DocState.SAVED_LOCALLY, state)
        assertFalse(DocumentStateResolver.isSavedOnHost(state))
    }

    @Test
    fun unknownTransportOutcomeIsNotTreatedAsQueued() {
        assertEquals(
            DocState.UNKNOWN_OUTCOME,
            DocumentStateResolver.resolve(DocSignals(outbox = OutboxState.UNKNOWN)),
        )
        // A rejection is a fact the user must act on, not a transient error.
        assertEquals(
            DocState.ATTENTION_REQUIRED,
            DocumentStateResolver.resolve(DocSignals(outbox = OutboxState.FAILED)),
        )
    }

    @Test
    fun exhaustedUnknownOutcomeAsksForRecovery() {
        assertEquals(
            DocState.RECOVERY_REQUIRED,
            DocumentStateResolver.resolve(
                DocSignals(
                    outbox = OutboxState.UNKNOWN,
                    attempts = SyncRetry.MAX_AUTO_ATTEMPTS,
                ),
            ),
        )
        assertEquals(
            DocState.UNKNOWN_OUTCOME,
            DocumentStateResolver.resolve(
                DocSignals(
                    outbox = OutboxState.UNKNOWN,
                    attempts = SyncRetry.MAX_AUTO_ATTEMPTS - 1,
                ),
            ),
        )
    }

    @Test
    fun pausedSyncIsNotReportedAsWaitingOrSaved() {
        assertEquals(
            DocState.PAUSED,
            DocumentStateResolver.resolve(
                DocSignals(outbox = OutboxState.QUEUED, syncPaused = true),
            ),
        )
        assertEquals(
            DocState.PAUSED,
            DocumentStateResolver.resolve(
                DocSignals(
                    hasLocalContent = true,
                    hasUnsyncedDraft = true,
                    syncPaused = true,
                ),
            ),
        )
        // Pausing never makes a queued edit look saved on the PC.
        assertFalse(
            DocumentStateResolver.isSavedOnHost(
                DocumentStateResolver.resolve(
                    DocSignals(outbox = OutboxState.QUEUED, syncPaused = true),
                ),
            ),
        )
    }

    @Test
    fun recoveryAndAttentionNeverClaimSavedOnPc() {
        listOf(
            DocState.RECOVERY_REQUIRED,
            DocState.ATTENTION_REQUIRED,
            DocState.UNKNOWN_OUTCOME,
            DocState.PAUSED,
        ).forEach { state ->
            assertFalse("$state must not claim the PC has the bytes", DocumentStateResolver.isSavedOnHost(state))
        }
    }

    @Test
    fun remoteAndPinnedStatesResolve() {
        assertEquals(DocState.REMOTE, DocumentStateResolver.resolve(DocSignals()))
        assertEquals(
            DocState.OFFLINE_PREPARED,
            DocumentStateResolver.resolve(DocSignals(hasLocalContent = true, offlinePrepared = true)),
        )
        assertEquals(
            DocState.DELETED,
            DocumentStateResolver.resolve(DocSignals(hasLocalContent = true, hostDeleted = true)),
        )
    }

    @Test
    fun offlinePreparedIsStorageStateNotUnsentWork() {
        assertFalse(DocumentStateResolver.mayNeedHostAction(DocState.OFFLINE_PREPARED))
        assertFalse(DocumentStateResolver.mayNeedHostAction(DocState.CACHED))
        assertFalse(DocumentStateResolver.mayNeedHostAction(DocState.REMOTE))
        assertTrue(DocumentStateResolver.mayNeedHostAction(DocState.SAVED_LOCALLY))
        assertTrue(DocumentStateResolver.mayNeedHostAction(DocState.WAITING_TO_SYNC))
        assertTrue(DocumentStateResolver.mayNeedHostAction(DocState.CONFLICT))
    }
}
