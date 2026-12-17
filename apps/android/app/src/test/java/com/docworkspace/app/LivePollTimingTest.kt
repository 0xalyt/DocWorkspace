package com.docworkspace.app

import com.docworkspace.app.core.LivePollTiming
import org.junit.Assert.assertEquals
import org.junit.Test

class LivePollTimingTest {
    @Test
    fun immediateUnsupportedHostKeepsTheOldCadence() {
        assertEquals(5_000L, LivePollTiming.unchangedDelayMs(elapsedMs = 100, fallbackMs = 5_000))
        assertEquals(2_500L, LivePollTiming.unchangedDelayMs(elapsedMs = 200, fallbackMs = 2_500))
        assertEquals(2_500L, LivePollTiming.unchangedDelayMs(elapsedMs = 3_000, fallbackMs = 2_500))
        assertEquals(0L, LivePollTiming.unchangedDelayMs(elapsedMs = 8_000, fallbackMs = 5_000))
        assertEquals(5_000L, LivePollTiming.unchangedDelayMs(elapsedMs = 1_500, fallbackMs = 5_000))
        assertEquals(0L, LivePollTiming.unchangedDelayMs(elapsedMs = 7_600, fallbackMs = 5_000))
    }

    @Test
    fun failuresBackOffWithoutGrowingWithoutBound() {
        assertEquals(1_000L, LivePollTiming.failureDelayMs(1))
        assertEquals(3_000L, LivePollTiming.failureDelayMs(3))
        assertEquals(5_000L, LivePollTiming.failureDelayMs(5))
        assertEquals(5_000L, LivePollTiming.failureDelayMs(20))
    }
}
