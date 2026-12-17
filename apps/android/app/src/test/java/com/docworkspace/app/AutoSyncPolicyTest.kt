package com.docworkspace.app

import com.docworkspace.app.core.AutoSyncPolicy
import com.docworkspace.app.core.DocState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSyncPolicyTest {
    @Test
    fun ordinaryUnsentStatesCanAutosendWhileConnected() {
        assertTrue(AutoSyncPolicy.shouldSend(true, false, DocState.SAVED_LOCALLY))
        assertTrue(AutoSyncPolicy.shouldSend(true, false, DocState.WAITING_TO_SYNC))
    }

    @Test
    fun cleanOfflinePausedAndDecisionStatesDoNotAutosend() {
        assertFalse(AutoSyncPolicy.shouldSend(true, false, DocState.RECONCILED_WITH_HOST))
        assertFalse(AutoSyncPolicy.shouldSend(true, false, DocState.CACHED))
        assertFalse(AutoSyncPolicy.shouldSend(false, false, DocState.SAVED_LOCALLY))
        assertFalse(AutoSyncPolicy.shouldSend(true, true, DocState.SAVED_LOCALLY))
        assertFalse(AutoSyncPolicy.shouldSend(true, false, DocState.CONFLICT))
        assertFalse(AutoSyncPolicy.shouldSend(true, false, DocState.UNKNOWN_OUTCOME))
        assertFalse(AutoSyncPolicy.shouldSend(true, false, DocState.DELETED))
        assertFalse(AutoSyncPolicy.shouldSend(true, false, DocState.SYNCING))
    }

    @Test
    fun onlyActivePushStatesCountAsInFlight() {
        assertTrue(AutoSyncPolicy.isInFlight(DocState.SYNCING))
        assertTrue(AutoSyncPolicy.isInFlight(DocState.HOST_COMMITTED_PENDING_RECONCILE))
        assertFalse(AutoSyncPolicy.isInFlight(DocState.WAITING_TO_SYNC))
        assertFalse(AutoSyncPolicy.isInFlight(DocState.CONFLICT))
    }
}
