package com.docworkspace.app

import com.docworkspace.app.core.HomeAction
import com.docworkspace.app.core.HomeSignals
import com.docworkspace.app.core.HomeSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeSummaryTest {

    private fun signals(
        checking: Boolean = false,
        connected: Boolean = true,
        pending: Int = 0,
        conflicts: Int = 0,
        failed: Int = 0,
        paused: Boolean = false,
    ) = HomeSignals(checking, connected, pending, conflicts, failed, paused, "14:32")

    @Test
    fun conflictsOutrankEverything() {
        val status = HomeSummary.of(signals(connected = false, pending = 4, conflicts = 2, failed = 3))
        assertEquals(HomeAction.REVIEW, status.action)
        assertEquals("2 documents need your decision", status.title)
    }

    @Test
    fun unreachablePcDoesNotClaimSuccess() {
        val status = HomeSummary.of(signals(connected = false))
        // Syncing cannot succeed while the PC is unreachable, so offering "Sync
        // now" would be a button that fails by design. The action is to look
        // for the computer again.
        assertEquals(HomeAction.RECONNECT, status.action)
        assertEquals("Your PC is not reachable", status.title)
        assertEquals(false, status.tone == com.docworkspace.app.core.Tone.SUCCESS)
    }

    @Test
    fun queuedEditsAreWaitingNotFailed() {
        val status = HomeSummary.of(signals(pending = 3))
        assertEquals("3 changes are waiting for your PC", status.title)
        assertEquals(HomeAction.SYNC, status.action)
    }

    @Test
    fun pausedIsStatedPlainly() {
        val status = HomeSummary.of(signals(pending = 1, paused = true))
        assertEquals("Automatic sync is paused", status.title)
        assertEquals(HomeAction.SETTINGS, status.action)
    }

    @Test
    fun calmWorkspaceHasNoActionAndIncludesLastCheck() {
        val status = HomeSummary.of(signals())
        assertEquals("Everything is in step", status.title)
        assertNull(status.action)
        assertEquals(true, status.body.contains("14:32"))
    }

    @Test
    fun certificateRefusalIsNotCalledUnreachable() {
        val status = HomeSummary.of(
            signals(connected = false).copy(certificateRefused = true),
        )
        assertEquals("PC certificate does not match", status.title)
        assertEquals(HomeAction.SETTINGS, status.action)
    }

    @Test
    fun accessRefusalIsNotCalledUnreachable() {
        val status = HomeSummary.of(
            signals(connected = false).copy(accessRefused = true),
        )
        assertEquals("This phone was refused", status.title)
        assertEquals(HomeAction.SETTINGS, status.action)
    }

    @Test
    fun failedWorkOutranksConnectionAndPending() {
        val status = HomeSummary.of(signals(connected = false, pending = 2, failed = 1))
        assertEquals(HomeAction.SETTINGS, status.action)
        assertEquals(true, status.title.startsWith("One change"))
    }
}
