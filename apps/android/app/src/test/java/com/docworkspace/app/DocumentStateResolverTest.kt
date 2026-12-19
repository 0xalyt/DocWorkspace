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

    @Test
    fun resolutionInvariantsHoldAcrossTheWholeSignalSpace() {
        val outboxes = listOf<OutboxState?>(null) + OutboxState.entries
        var cases = 0
        for (bits in 0 until 128) {
            val hasLocalContent = bits and 1 != 0
            val offlinePrepared = bits and 2 != 0
            val hasUnsyncedDraft = bits and 4 != 0
            val hostAcknowledged = bits and 8 != 0
            val hasOpenConflict = bits and 16 != 0
            val hostDeleted = bits and 32 != 0
            val syncPaused = bits and 64 != 0
            for (outbox in outboxes) {
                for (attempts in 0..SyncRetry.MAX_AUTO_ATTEMPTS) {
                    val signals = DocSignals(
                        hasLocalContent = hasLocalContent,
                        offlinePrepared = offlinePrepared,
                        hasUnsyncedDraft = hasUnsyncedDraft,
                        hostAcknowledged = hostAcknowledged,
                        outbox = outbox,
                        attempts = attempts,
                        hasOpenConflict = hasOpenConflict,
                        hostDeleted = hostDeleted,
                        syncPaused = syncPaused,
                    )
                    val state = DocumentStateResolver.resolve(signals)
                    val name = "state=$state signals=$signals"
                    cases++

                    if (hostDeleted) {
                        assertEquals("$name: deletion must dominate recovery and sync noise", DocState.DELETED, state)
                    } else if (hasOpenConflict) {
                        assertEquals("$name: an open conflict must never be hidden", DocState.CONFLICT, state)
                    }

                    if (outbox != null || hasUnsyncedDraft || hasOpenConflict || hostDeleted) {
                        assertFalse("$name: unfinished local work cannot be reconciled", DocumentStateResolver.isSavedOnHost(state))
                    }
                    if (state == DocState.RECONCILED_WITH_HOST) {
                        assertTrue("$name: reconciled requires host acknowledgement", hostAcknowledged)
                        assertTrue("$name: reconciled cannot have an active operation", outbox == null)
                        assertFalse("$name: reconciled cannot hide a draft", hasUnsyncedDraft)
                        assertFalse("$name: reconciled cannot hide a conflict", hasOpenConflict)
                        assertFalse("$name: reconciled cannot hide deletion", hostDeleted)
                    }
                    when (state) {
                        DocState.UNKNOWN_OUTCOME -> {
                            assertEquals("$name: unknown outcome requires an unknown operation", OutboxState.UNKNOWN, outbox)
                            assertTrue("$name: retry budget remains", attempts < SyncRetry.MAX_AUTO_ATTEMPTS)
                        }
                        DocState.RECOVERY_REQUIRED -> {
                            assertEquals("$name: recovery requires an unknown operation", OutboxState.UNKNOWN, outbox)
                            assertTrue("$name: recovery requires the exhausted retry budget", attempts >= SyncRetry.MAX_AUTO_ATTEMPTS)
                        }
                        DocState.PAUSED -> {
                            assertTrue("$name: paused requires the user's pause choice", syncPaused)
                            assertTrue(
                                "$name: paused requires local work",
                                hasUnsyncedDraft || outbox == OutboxState.QUEUED,
                            )
                        }
                        DocState.OFFLINE_PREPARED -> assertTrue("$name: offline state requires offline evidence", offlinePrepared)
                        else -> Unit
                    }
                    assertEquals("$name: host-saved is a one-state fact", state == DocState.RECONCILED_WITH_HOST, DocumentStateResolver.isSavedOnHost(state))
                    assertTrue("$name: every state needs user-facing language", DocumentStateResolver.label(state).isNotBlank())
                    if (state != DocState.RECONCILED_WITH_HOST) {
                        assertFalse("$name: only reconciliation may say saved to Windows", DocumentStateResolver.label(state) == "Saved to Windows")
                    }
                }
            }
        }
        assertEquals("exhaustive signal matrix size", 128 * 6 * (SyncRetry.MAX_AUTO_ATTEMPTS + 1), cases)
    }
}
