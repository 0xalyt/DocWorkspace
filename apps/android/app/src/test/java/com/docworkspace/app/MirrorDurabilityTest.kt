package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.MirrorEntity
import com.docworkspace.app.sync.MirrorEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MirrorDurabilityTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun unreachablePcLeavesStartAsDurableQueuedIntent() = runBlocking {
        val engine = MirrorEngine(db, FileStore(context), { null }, { Long.MAX_VALUE })

        val report = engine.start("root", "Documents", "Projects", MirrorEngine.MODE_ONCE)

        assertEquals(MirrorEngine.STATE_QUEUED, report.state)
        val job = db.mirrorDao().find("root", "Projects")
        assertEquals(MirrorEngine.STATE_QUEUED, job?.state)
        assertEquals(MirrorEngine.MODE_ONCE, job?.mode)
        assertTrue(job?.message.orEmpty().contains("Waiting for your PC"))
    }

    @Test
    fun interruptedWorkIsQueuedAgainAndOneShotCompletionDoesNotBecomeContinuous() = runBlocking {
        db.mirrorDao().upsert(row(rootId = "root", dirPath = "Interrupted", mode = MirrorEngine.MODE_ONCE, state = MirrorEngine.STATE_RUNNING, updatedAt = 1))
        db.mirrorDao().upsert(row(rootId = "root", dirPath = "DoneOnce", mode = MirrorEngine.MODE_ONCE, state = MirrorEngine.STATE_DONE, updatedAt = 2))
        db.mirrorDao().upsert(row(rootId = "root", dirPath = "Keep", mode = MirrorEngine.MODE_KEEP, state = MirrorEngine.STATE_DONE, updatedAt = 3))
        db.mirrorDao().upsert(row(rootId = "root", dirPath = "PausedKeep", mode = MirrorEngine.MODE_KEEP, state = MirrorEngine.STATE_PAUSED, updatedAt = 4))
        db.mirrorDao().upsert(row(rootId = "root", dirPath = "StoppedKeep", mode = MirrorEngine.MODE_KEEP, state = MirrorEngine.STATE_CANCELLED, updatedAt = 5))

        db.mirrorDao().parkRunning()
        val due = db.mirrorDao().due()

        assertEquals(MirrorEngine.STATE_QUEUED, db.mirrorDao().find("root", "Interrupted")?.state)
        assertEquals(listOf("Interrupted", "Keep"), due.map { it.dirPath })
    }

    private fun row(
        rootId: String,
        dirPath: String,
        mode: String,
        state: String,
        updatedAt: Long,
    ) = MirrorEntity(
        rootId = rootId,
        rootName = "Documents",
        dirPath = dirPath,
        mode = mode,
        state = state,
        total = 10,
        done = 0,
        skipped = 0,
        failed = 0,
        bytesTotal = 100,
        bytesDone = 0,
        message = null,
        updatedAt = updatedAt,
    )
}
