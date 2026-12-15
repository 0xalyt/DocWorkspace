package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.sync.SyncEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A resolved conflict must not leave its marker behind as a permanent failed change. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConflictResolutionCleanupTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var engine: SyncEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        engine = SyncEngine(db, FileStore(context)) { null }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun op(id: String, fileId: String, state: String, error: String?) = OutboxEntity(
        opId = id,
        fileId = fileId,
        baseRev = 2,
        content = "text",
        hostHash = null,
        state = state,
        attempts = 1,
        lastError = error,
        createdAt = 1,
    )

    @Test
    fun resolutionRetiresOnlyTheConflictMarkerForThatDocument() = runBlocking {
        db.outboxDao().upsert(op("conflict-op", "doc", "FAILED", "conflict awaiting resolution"))
        db.outboxDao().upsert(op("real-failure", "doc", "FAILED", "permission denied"))
        db.outboxDao().upsert(op("other-doc", "other", "FAILED", "conflict awaiting resolution"))
        db.outboxDao().upsert(op("queued", "doc", "QUEUED", null))

        engine.retireResolvedConflictOps("doc")

        val remaining = db.outboxDao().all().map { it.opId }.toSet()
        assertEquals(setOf("real-failure", "other-doc", "queued"), remaining)
        assertTrue("conflict-op" !in remaining)
    }
}
