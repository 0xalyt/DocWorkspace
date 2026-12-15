package com.docworkspace.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.docworkspace.app.sync.SyncWorker
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Any network may carry a valid route now — Wi-Fi for LAN, mobile data for a
 * private overlay — so background work requires connectivity rather than an
 * unmetered network and remains a single unique schedule.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncSchedulingTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    @Test
    fun periodicWorkIsUniqueAndConnected() {
        SyncWorker.schedulePeriodic(context)
        SyncWorker.schedulePeriodic(context)

        val infos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("docworkspace-sync-periodic")
            .get(10, TimeUnit.SECONDS)

        assertEquals("UPDATE must keep one periodic schedule", 1, infos.size)
        assertEquals(NetworkType.CONNECTED, infos.single().constraints.requiredNetworkType)
        assertTrue(infos.single().state.isFinished.not())
    }

    @Test
    fun manualRequestIsUniqueAndConnected() {
        SyncWorker.requestNow(context)
        SyncWorker.requestNow(context)

        val infos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("docworkspace-sync-now")
            .get(10, TimeUnit.SECONDS)

        assertEquals("KEEP must not enqueue two in-flight manual pushes", 1, infos.size)
        assertEquals(NetworkType.CONNECTED, infos.single().constraints.requiredNetworkType)
    }
}