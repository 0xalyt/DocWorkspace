package com.docworkspace.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeScheduleTest {
    @Test
    fun pendingOfflineWorkGetsTheTightestProbeCadence() {
        assertEquals(ProbeSchedule.OFFLINE_PENDING_MS, ProbeSchedule.foregroundDelayMs(online = false, pendingCount = 1))
        assertEquals(ProbeSchedule.OFFLINE_IDLE_MS, ProbeSchedule.foregroundDelayMs(online = false, pendingCount = 0))
        assertEquals(ProbeSchedule.ONLINE_MS, ProbeSchedule.foregroundDelayMs(online = true, pendingCount = 1))
    }

    @Test
    fun activeSyncIsAlreadyTheHostProbe() {
        assertFalse(ProbeSchedule.shouldProbe(syncing = true))
        assertTrue(ProbeSchedule.shouldProbe(syncing = false))
    }
}
