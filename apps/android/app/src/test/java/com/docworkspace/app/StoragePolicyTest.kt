package com.docworkspace.app

import com.docworkspace.app.core.StoragePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoragePolicyTest {

    private val mb = 1024L * 1024

    @Test
    fun downloadAllowedWhenWithinQuotaAndDisk() {
        val check = StoragePolicy.canPrepare(
            fileSize = 10 * mb,
            usedBytes = 100 * mb,
            quotaBytes = 512 * mb,
            freeDiskBytes = 4096 * mb,
        )
        assertTrue(check.allowed)
    }

    @Test
    fun downloadRefusedWhenItWouldCrossTheQuota() {
        val check = StoragePolicy.canPrepare(
            fileSize = 500 * mb,
            usedBytes = 100 * mb,
            quotaBytes = 512 * mb,
            freeDiskBytes = 4096 * mb,
        )
        assertFalse(check.allowed)
        assertTrue(check.reason!!.contains("storage limit"))
    }

    @Test
    fun downloadRefusedWhenDeviceStorageIsLow() {
        val check = StoragePolicy.canPrepare(
            fileSize = 20 * mb,
            usedBytes = 0,
            quotaBytes = 512 * mb,
            freeDiskBytes = 4 * mb,
        )
        assertFalse(check.allowed)
        assertTrue(check.reason!!.contains("storage is too low"))
    }

    @Test
    fun evictionPlanUsesLeastRecentlyUsedAndStopsWhenSatisfied() {
        val candidates = listOf(
            StoragePolicy.EvictionCandidate("newest", 40 * mb, 3_000),
            StoragePolicy.EvictionCandidate("oldest", 30 * mb, 1_000),
            StoragePolicy.EvictionCandidate("middle", 30 * mb, 2_000),
        )
        val plan = StoragePolicy.evictionPlan(candidates, 40 * mb)
        assertEquals(listOf("oldest", "middle"), plan.map { it.fileId })
        assertTrue(plan.sumOf { it.size } >= 40 * mb)
    }

    @Test
    fun emptyPlanWhenNothingIsNeeded() {
        assertTrue(
            StoragePolicy.evictionPlan(
                listOf(StoragePolicy.EvictionCandidate("a", 10 * mb, 1)),
                neededBytes = 0,
            ).isEmpty(),
        )
    }

    @Test
    fun bytesFormattingIsReadable() {
        assertEquals("512 B", StoragePolicy.formatBytes(512))
        assertEquals("1.0 KB", StoragePolicy.formatBytes(1024))
        assertEquals("2.0 MB", StoragePolicy.formatBytes(2 * mb))
        assertEquals("72 MB", StoragePolicy.formatBytes(72 * mb))
        assertEquals("72.5 MB", StoragePolicy.formatBytes(72 * mb + 512 * 1024))
        assertEquals("80 MB", StoragePolicy.formatBytes(80 * mb))
    }
}
