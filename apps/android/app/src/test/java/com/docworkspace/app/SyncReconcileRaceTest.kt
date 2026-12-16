package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.DraftEntity
import com.docworkspace.app.data.DraftJournalLock
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.sync.SyncEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pins the queueing invariant behind the manual/background sync race fix. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncReconcileRaceTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var files: FileStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        files = FileStore(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun committedOperationIsNotRetiredBeforeDraftRebaseCanEnterJournalLock() = runBlocking {
        val fileId = "race-doc"
        val target = files.cacheFile(fileId, "race-doc.md")
        files.writeSynced(target, "intermediate")
        db.cacheDao().upsert(
            CacheEntry(
                fileId = fileId,
                hostId = "host",
                rootId = "root",
                relPath = "race-doc.md",
                name = "race-doc.md",
                size = target.length(),
                rev = 3,
                contentHash = "old-hash",
                localPath = target.absolutePath,
                cachedAt = 1,
                lastAccess = 1,
                pinned = false,
                pinReason = null,
                acknowledged = true,
            ),
        )
        db.draftDao().upsert(DraftEntity(fileId, 3, "final", 2))
        files.writeAtomicSynced(files.journalFile(fileId), "final")
        files.writeAtomicSynced(files.journalMetaFile(fileId), "3")
        val op = OutboxEntity(
            opId = "committed-op",
            fileId = fileId,
            baseRev = 3,
            content = "intermediate",
            hostHash = null,
            state = "SYNCING",
            attempts = 1,
            lastError = null,
            createdAt = 1,
        )
        db.outboxDao().upsert(op)
        val engine = SyncEngine(db, files) { null }

        DraftJournalLock.mutex.lock()
        val job = launch(Dispatchers.IO) {
            engine.reconcile(op, newRev = 4, hash = "new-hash", hostHash = null)
        }
        try {
            // The cache update happens immediately before reconciliation enters
            // the journal lock. Once it is visible, the old implementation had
            // already deleted the committed op while still being unable to
            // rebase/queue the newer draft. That observable gap created the
            // duplicate stale-base send.
            withTimeout(2_000) {
                while (db.cacheDao().find(fileId)?.rev != 4L) delay(5)
            }
            assertNotNull(
                "the committed op must remain visible until the draft transition is atomic",
                db.outboxDao().find("committed-op"),
            )
        } finally {
            if (DraftJournalLock.mutex.isLocked) DraftJournalLock.mutex.unlock()
        }
        job.join()

        assertNull(db.outboxDao().find("committed-op"))
        val draft = db.draftDao().find(fileId)
        assertNotNull(draft)
        assertEquals(4L, draft!!.baseRev)
        assertEquals("final", draft.content)
        val followUps = db.outboxDao().all()
        assertEquals(1, followUps.size)
        assertEquals(4L, followUps[0].baseRev)
        assertEquals("final", followUps[0].content)
        assertEquals("QUEUED", followUps[0].state)
    }
}
