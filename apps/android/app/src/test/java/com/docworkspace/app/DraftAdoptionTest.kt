package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.DraftEntity
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.data.Repository
import com.docworkspace.app.data.SecureStore
import com.docworkspace.app.sync.SyncEngine
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A draft can exist with no outbox row: the journal was written and the process
 * died before the send, or the person saved with sync paused. Home used to say
 * "Everything is in step" while those documents still said "Saved on this
 * phone", and the draft was never sent. These tests pin the two halves of the
 * fix: the count sees the draft, and the next sync queues it once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DraftAdoptionTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var files: FileStore
    private lateinit var repo: Repository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        files = FileStore(context)
        repo = Repository(context, db, files, SecureStore(context))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun entry(id: String, body: String, acknowledged: Boolean = false): CacheEntry {
        val local = File(files.cacheDir, "$id.md")
        local.writeText(body)
        return CacheEntry(
            fileId = id,
            hostId = "host",
            rootId = "root",
            relPath = "$id.md",
            name = "$id.md",
            size = local.length(),
            rev = 3,
            contentHash = "hash-$id",
            localPath = local.absolutePath,
            cachedAt = 1,
            lastAccess = 1,
            pinned = false,
            pinReason = null,
            acknowledged = acknowledged,
        )
    }

    private fun engine() = SyncEngine(db, files) { null }

    @Test
    fun countsIncludeADraftThatHasNoQueuedOperation() = runBlocking {
        db.cacheDao().upsert(entry("doc", "old"))
        db.draftDao().upsert(DraftEntity("doc", 3, "new words", 2))

        assertEquals(1 to 0, repo.counts())
    }

    @Test
    fun countsDoNotDoubleCountADraftThatAlreadyHasAnOperation() = runBlocking {
        db.cacheDao().upsert(entry("doc", "old"))
        db.draftDao().upsert(DraftEntity("doc", 3, "new words", 2))
        db.outboxDao().upsert(
            OutboxEntity("op", "doc", 3, "new words", null, "QUEUED", 0, null, 2),
        )

        assertEquals(1 to 0, repo.counts())
    }

    @Test
    fun theNextSyncQueuesTheDraftOnce() = runBlocking {
        db.cacheDao().upsert(entry("doc", "old"))
        db.draftDao().upsert(DraftEntity("doc", 3, "new words", 2))

        val adopted = engine().adoptUnqueuedDrafts()
        assertEquals(1, adopted)

        val ops = db.outboxDao().all()
        assertEquals(1, ops.size)
        assertEquals("doc", ops[0].fileId)
        assertEquals(3, ops[0].baseRev)
        assertEquals("new words", ops[0].content)
        assertEquals("QUEUED", ops[0].state)
        assertNotNull(db.draftDao().find("doc"))

        assertEquals(0, engine().adoptUnqueuedDrafts())
        assertEquals(1, db.outboxDao().all().size)
    }


    @Test
    fun fullSyncStillAdoptsLocalDraftsWhileThePcIsUnreachable() = runBlocking {
        db.cacheDao().upsert(entry("offline-doc", "old"))
        db.draftDao().upsert(DraftEntity("offline-doc", 3, "safe offline words", 2))

        engine().syncAll(force = true)

        val op = db.outboxDao().all().single()
        assertEquals("offline-doc", op.fileId)
        assertEquals("safe offline words", op.content)
        assertEquals("QUEUED", op.state)
    }

    @Test
    fun aDraftThatMatchesTheConfirmedCopyIsNotSentAgain() = runBlocking {
        db.cacheDao().upsert(entry("doc", "same words", acknowledged = true))
        db.draftDao().upsert(DraftEntity("doc", 4, "same words", 2))
        val journal = files.journalFile("doc")
        journal.parentFile?.mkdirs()
        journal.writeText("same words")

        val adopted = engine().adoptUnqueuedDrafts()

        assertEquals(0, adopted)
        assertTrue(db.outboxDao().all().isEmpty())
        assertFalse(db.draftDao().find("doc") != null)
        assertFalse(journal.exists())
        assertEquals(0, repo.counts().first)
    }
}
