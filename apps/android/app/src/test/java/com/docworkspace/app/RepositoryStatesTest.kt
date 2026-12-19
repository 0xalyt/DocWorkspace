package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.core.DocState
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.ConflictEntity
import com.docworkspace.app.data.DraftEntity
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.data.Repository
import com.docworkspace.app.data.SecureStore
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Real Room database, real DAOs, in-memory. This covers the folder-state batch
 * added for Phase 8: one page of documents must cost a handful of queries, not
 * four per file, and it must produce the same state as the single-file path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RepositoryStatesTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var files: FileStore
    private lateinit var repo: Repository
    private val queries = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> queries.add(sql) }, Executor { it.run() })
            .build()
        files = FileStore(context)
        repo = Repository(context, db, files, SecureStore(context))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun entry(id: String, pinned: Boolean = false): CacheEntry {
        val local = File(files.cacheDir, "$id.md")
        local.writeText("# $id\n")
        return CacheEntry(
            fileId = id,
            hostId = "host",
            rootId = "root",
            relPath = "$id.md",
            name = "$id.md",
            size = local.length(),
            rev = 1,
            contentHash = "hash-$id",
            localPath = local.absolutePath,
            cachedAt = 1,
            lastAccess = 1,
            pinned = pinned,
            pinReason = null,
        )
    }

    @Test
    fun folderStatesUseAConstantNumberOfQueriesAndMatchTheSingleFilePath() = runBlocking {
        val entries = (1..40).map { entry("doc-$it", pinned = it % 10 == 0) }
        entries.forEach { db.cacheDao().upsert(it) }
        db.draftDao().upsert(DraftEntity("doc-2", 1, "unsaved", 1))
        db.outboxDao().upsert(
            OutboxEntity("op-1", "doc-3", 1, "queued edit", null, "QUEUED", 0, null, 1),
        )
        db.conflictDao().insert(
            ConflictEntity("conflict-1", "doc-4", "doc-4.md", "mine", 1, 2, "host", "changed", 1, null),
        )

        queries.clear()
        val states = repo.statesFor(entries.map { it.fileId })
        val batchQueries = queries.size
        println("statesFor(${entries.size}) queries=$batchQueries: ${queries.joinToString(" | ")}")

        assertEquals(entries.size, states.size)
        assertTrue("expected a constant number of statements, saw $batchQueries", batchQueries <= 9)
        assertEquals(DocState.SAVED_LOCALLY, states["doc-2"])
        assertEquals(DocState.CONFLICT, states["doc-4"])
        assertTrue(states["doc-1"] != null)
        for (id in listOf("doc-1", "doc-2", "doc-3", "doc-4", "doc-10")) {
            assertEquals("single-file state must agree for $id", repo.stateFor(id), states[id])
        }

        queries.clear()
        repo.stateFor("doc-1")
        assertTrue("single-file path still works", queries.isNotEmpty())
    }

    @Test
    fun offlineAvailabilityStaysVisibleWhenSyncStateIsReconciled() = runBlocking {
        val mirrored = entry("mirrored-offline", pinned = true).copy(acknowledged = true)
        val ordinary = entry("ordinary-remote")
        db.cacheDao().upsert(mirrored)
        db.cacheDao().upsert(ordinary)

        val snapshot = repo.stateSnapshotFor(listOf(mirrored.fileId, ordinary.fileId))

        assertEquals(DocState.RECONCILED_WITH_HOST, snapshot.states[mirrored.fileId])
        assertEquals(DocState.CACHED, snapshot.states[ordinary.fileId])
        assertTrue(mirrored.fileId in snapshot.offlinePrepared)
        assertFalse(ordinary.fileId in snapshot.offlinePrepared)
    }

    @Test
    fun offlineAvailabilityRequiresCompleteBytes() = runBlocking {
        val pinned = entry("pinned-damaged", pinned = true).copy(acknowledged = true)
        db.cacheDao().upsert(pinned)
        val local = File(pinned.localPath)
        local.writeText("# pinned-damaged") // one byte shorter than the recorded copy

        val damaged = repo.stateSnapshotFor(listOf(pinned.fileId))
        assertEquals(DocState.RECONCILED_WITH_HOST, damaged.states[pinned.fileId])
        assertFalse(pinned.fileId in damaged.offlinePrepared)

        db.cacheDao().upsert(pinned.copy(acknowledged = false))
        val unacknowledged = repo.stateSnapshotFor(listOf(pinned.fileId))
        assertEquals(DocState.REMOTE, unacknowledged.states[pinned.fileId])
        assertFalse(pinned.fileId in unacknowledged.offlinePrepared)

        local.writeText("# pinned-damaged\n")
        val repaired = repo.stateSnapshotFor(listOf(pinned.fileId))
        assertTrue(pinned.fileId in repaired.offlinePrepared)
    }

    @Test
    fun aDirectoryCannotImpersonateACompletePinnedFile() = runBlocking {
        val impostor = entry("pinned-directory", pinned = true)
        val local = File(impostor.localPath)
        local.delete()
        local.mkdirs()
        db.cacheDao().upsert(impostor.copy(size = local.length()))

        val snapshot = repo.stateSnapshotFor(listOf(impostor.fileId))

        assertFalse(impostor.fileId in snapshot.offlinePrepared)
        assertEquals(DocState.REMOTE, snapshot.states[impostor.fileId])
    }

    @Test
    fun aZeroBytePinnedFileCanBeCompleteWhenItsRecordedSizeIsZero() = runBlocking {
        val empty = entry("pinned-empty", pinned = true)
        val local = File(empty.localPath)
        local.writeBytes(ByteArray(0))
        db.cacheDao().upsert(empty.copy(size = 0))

        val snapshot = repo.stateSnapshotFor(listOf(empty.fileId))

        assertTrue(empty.fileId in snapshot.offlinePrepared)
    }

    @Test
    fun offlineReadyCountExcludesIncompletePinnedCopies() = runBlocking {
        val ready = entry("count-ready", pinned = true)
        val incomplete = entry("count-incomplete", pinned = true)
        db.cacheDao().upsert(ready)
        db.cacheDao().upsert(incomplete)
        File(incomplete.localPath).writeText("x")

        assertEquals(1, repo.pinnedCountFlow().first())
    }

    @Test
    fun suppliedFileEvidenceControlsPresenceWithoutTouchingTheCachedBytes() = runBlocking {
        val cached = entry("presence-evidence")

        val missing = repo.statesFor(
            listOf(cached.fileId),
            localFilePresence = { false },
            entryEvidence = listOf(cached),
        )
        val present = repo.statesFor(
            listOf(cached.fileId),
            localFilePresence = { true },
            entryEvidence = listOf(cached),
        )

        assertEquals(DocState.REMOTE, missing[cached.fileId])
        assertEquals(DocState.CACHED, present[cached.fileId])
        assertTrue("the evidence check must not delete or rewrite bytes", File(cached.localPath).isFile)
    }

    @Test
    fun recentDocumentsUseOneSqlWindowAndSkipUnavailableRows() = runBlocking {
        val rows = (1..12).map { index ->
            entry("recent-$index").copy(lastAccess = index.toLong())
        }
        rows.forEach { db.cacheDao().upsert(it) }
        File(rows.first { it.fileId == "recent-12" }.localPath).delete()
        val deleted = rows.first { it.fileId == "recent-11" }
        db.cacheDao().upsert(deleted.copy(hostDeleted = true))

        queries.clear()
        val recents = repo.recentDocuments(4)

        assertEquals(
            listOf("recent-10", "recent-9", "recent-8", "recent-7"),
            recents.map { it.fileId },
        )
        val selectQueries = queries.count { "FROM cache_entries" in it }
        assertEquals("one bounded SQL window should satisfy a healthy cache: ${queries.joinToString(" | ")}", 1, selectQueries)
    }

    @Test
    fun liveHostRowsClearStaleRemovedStateWithoutTouchingBytes() = runBlocking {
        val cached = entry("returned")
        db.cacheDao().upsert(cached.copy(hostDeleted = true))
        db.cacheDao().upsert(entry("still-gone").copy(hostDeleted = true))

        repo.reconcileLiveCacheEntries(listOf(cached.fileId))

        assertFalse(db.cacheDao().find(cached.fileId)!!.hostDeleted)
        assertTrue(db.cacheDao().find("still-gone")!!.hostDeleted)
        assertTrue("cached bytes are evidence and must remain", File(cached.localPath).isFile)
        assertTrue(repo.stateFor(cached.fileId) != DocState.DELETED)
    }

    @Test
    fun pinnedQueriesExcludeUnpinnedAndCountCorrectly() = runBlocking {
        (1..5).forEach { db.cacheDao().upsert(entry("pin-$it", pinned = it <= 2)) }
        assertEquals(2, repo.pinnedCount())
        val pinned = repo.pinnedEntries()
        assertEquals(listOf("pin-1.md", "pin-2.md"), pinned.map { it.name }.sorted())
    }

    @Test
    fun pinCachedMovesExistingBytesWithoutNetwork() = runBlocking {
        val cached = entry("protect-me")
        db.cacheDao().upsert(cached)
        val original = File(cached.localPath)
        original.writeText("bytes already verified on this phone")
        db.cacheDao().upsert(cached.copy(size = original.length()))

        val result = repo.pinCached(cached.fileId)

        assertTrue(result.success)
        val updated = db.cacheDao().find(cached.fileId)!!
        assertTrue(updated.pinned)
        assertEquals("OFFLINE", updated.pinReason)
        assertFalse("volatile cache file must move, not duplicate", original.exists())
        assertEquals(
            "bytes already verified on this phone",
            File(updated.localPath).readText(),
        )
    }

    @Test
    fun pinCachedRefusesATruncatedLocalCopy() = runBlocking {
        val cached = entry("truncated")
        db.cacheDao().upsert(cached)
        File(cached.localPath).writeText("x")

        val result = repo.pinCached(cached.fileId)

        assertFalse(result.success)
        assertFalse(db.cacheDao().find(cached.fileId)!!.pinned)
    }
    @Test
    fun unpinMovesProtectedBytesBackToVolatileCache() = runBlocking {
        val cached = entry("unpin-me")
        db.cacheDao().upsert(cached)
        assertTrue(repo.pinCached(cached.fileId).success)
        val pinnedPath = db.cacheDao().find(cached.fileId)!!.localPath

        assertTrue(repo.unpin(cached.fileId))

        val updated = db.cacheDao().find(cached.fileId)!!
        assertFalse(updated.pinned)
        assertFalse(File(pinnedPath).exists())
        assertEquals("# unpin-me\n", File(updated.localPath).readText())
    }

    @Test
    fun unpinRefusesWhileAnUnsentDraftExists() = runBlocking {
        val cached = entry("draft-protected")
        db.cacheDao().upsert(cached)
        assertTrue(repo.pinCached(cached.fileId).success)
        db.draftDao().upsert(DraftEntity(cached.fileId, 1, "unsent", 1))

        assertFalse(repo.unpin(cached.fileId))

        val updated = db.cacheDao().find(cached.fileId)!!
        assertTrue(updated.pinned)
        assertTrue(File(updated.localPath).isFile)
    }

}
