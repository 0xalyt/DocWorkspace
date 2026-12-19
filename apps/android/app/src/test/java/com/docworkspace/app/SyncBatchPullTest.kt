package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.ConflictEntity
import com.docworkspace.app.data.DraftEntity
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.net.ApiException
import com.docworkspace.app.net.FileMetaBatchItem
import com.docworkspace.app.net.FileMetaBatchResponse
import com.docworkspace.app.net.FileMetaDto
import com.docworkspace.app.net.HostApi
import com.docworkspace.app.net.MetadataRefreshClient
import com.docworkspace.app.sync.SyncEngine
import java.io.File
import java.security.MessageDigest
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

/** Pins the batched sync refresh contract without needing a TLS server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncBatchPullTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var files: FileStore

    private class FakeRefreshClient : MetadataRefreshClient {
        val batchSizes = mutableListOf<Int>()
        var metaCalls = 0
        var downloadCalls = 0
        var batchError: Exception? = null
        var metaError: Exception? = null
        val items = mutableMapOf<String, FileMetaBatchItem>()
        val singleMeta = mutableMapOf<String, FileMetaDto>()
        val downloads = mutableMapOf<String, Triple<ByteArray, Long, String>>()

        override fun meta(fileId: String): FileMetaDto {
            metaCalls++
            metaError?.let { throw it }
            return singleMeta[fileId] ?: throw ApiException(404, "missing")
        }

        override fun metaBatch(fileIds: List<String>): FileMetaBatchResponse {
            batchSizes.add(fileIds.size)
            batchError?.let { throw it }
            return FileMetaBatchResponse(
                fileIds.map { id -> items[id] ?: FileMetaBatchItem(fileId = id, status = "MISSING") },
            )
        }

        override fun downloadTo(
            fileId: String,
            target: File,
            expectedSize: Long,
            onProgress: (written: Long, total: Long) -> Unit,
        ): HostApi.DownloadResult {
            downloadCalls++
            val download = downloads[fileId] ?: throw java.io.IOException("no download fixture")
            target.parentFile?.mkdirs()
            target.writeBytes(download.first)
            onProgress(download.first.size.toLong(), download.first.size.toLong())
            val sha256 = MessageDigest.getInstance("SHA-256").digest(download.first).joinToString("") { "%02x".format(it) }
            return HostApi.DownloadResult(download.first.size.toLong(), download.second, download.third, sha256)
        }
    }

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

    private suspend fun cache(id: String, hash: String = "old-$id", rev: Long = 1): CacheEntry {
        val target = files.cacheFile(id, "$id.md")
        files.writeSynced(target, "old bytes")
        val entry = CacheEntry(
            fileId = id,
            hostId = "host",
            rootId = "root",
            relPath = "$id.md",
            name = "$id.md",
            size = target.length(),
            rev = rev,
            contentHash = hash,
            localPath = target.absolutePath,
            cachedAt = 1,
            lastAccess = 1,
            pinned = false,
            pinReason = null,
            acknowledged = true,
        )
        db.cacheDao().upsert(entry)
        return entry
    }

    private fun ok(id: String, hash: String, rev: Long, size: Long = 9): FileMetaBatchItem =
        FileMetaBatchItem(
            fileId = id,
            status = "OK",
            name = "$id.md",
            relPath = "$id.md",
            size = size,
            rev = rev,
            contentHash = hash,
            editable = true,
            capability = "markdown",
            mime = "text/markdown",
        )

    @Test
    fun syncAllResolvesTheHostClientOncePerPass() = runBlocking {
        var calls = 0
        val engine = SyncEngine(db, files) {
            calls++
            null
        }

        engine.syncAll()

        assertEquals(1, calls)
    }

    @Test
    fun oneBatchRequestPreservesPresentMissingUnavailableAndUpdatedMeanings() = runBlocking {
        cache("same", hash = "same-hash", rev = 2)
        cache("gone")
        cache("paused")
        cache("changed")
        val client = FakeRefreshClient()
        client.items["same"] = ok("same", "same-hash", rev = 2)
        client.items["gone"] = FileMetaBatchItem(fileId = "gone", status = "MISSING")
        client.items["paused"] = FileMetaBatchItem(fileId = "paused", status = "UNAVAILABLE")
        client.items["changed"] = ok("changed", "new-hash", rev = 3, size = 4)
        client.downloads["changed"] = Triple("new!".toByteArray(), 3, "new-hash")
        val engine = SyncEngine(db, files) { null }

        val result = engine.pullChanges(client)

        assertEquals(listOf(4), client.batchSizes)
        assertEquals(0, client.metaCalls)
        assertEquals(1, client.downloadCalls)
        assertEquals(1, result.updated)
        assertEquals(1, result.deleted)
        assertEquals(1, result.failed)
        assertTrue(db.cacheDao().find("gone")!!.hostDeleted)
        assertFalse(db.cacheDao().find("paused")!!.hostDeleted)
        val changed = db.cacheDao().find("changed")!!
        assertEquals(3L, changed.rev)
        assertEquals("new-hash", changed.contentHash)
        assertEquals("new!", File(changed.localPath).readText())
        val expectedSha256 = MessageDigest.getInstance("SHA-256").digest("new!".toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(expectedSha256, changed.localSha256)
    }

    @Test
    fun conflictMarkersDoNotAppearAsIndependentSyncDetailsRows() = runBlocking {
        db.outboxDao().upsert(
            OutboxEntity("conflict-op", "conflicted", 1, "mine", null, "FAILED", 1, "conflict awaiting resolution", 1),
        )
        db.outboxDao().upsert(
            OutboxEntity("real-failure", "create-me", 0, "", null, "FAILED", 3, "Windows paused sharing, or this phone no longer has access", 1, kind = "create_file", fileName = "create-me.txt"),
        )
        val engine = SyncEngine(db, files) { null }

        val issues = engine.issues()

        assertEquals(listOf("real-failure"), issues.map { it.opId })
    }

    @Test
    fun anAlreadyMissingFileDoesNotRepeatDeletionNewsOnEverySync() = runBlocking {
        val cached = cache("already-gone")
        db.cacheDao().upsert(cached.copy(hostDeleted = true))
        val client = FakeRefreshClient()
        client.items["already-gone"] = FileMetaBatchItem(fileId = "already-gone", status = "MISSING")
        val engine = SyncEngine(db, files) { null }

        val result = engine.pullChanges(client)

        assertEquals(0, result.deleted)
        assertTrue(db.cacheDao().find("already-gone")!!.hostDeleted)
    }

    @Test
    fun anOlderHostWithoutTheBatchEndpointFallsBackToSingleMetadataRequests() = runBlocking {
        cache("legacy")
        val client = FakeRefreshClient()
        client.batchError = ApiException(404, "unknown endpoint")
        client.singleMeta["legacy"] = FileMetaDto(
            fileId = "legacy",
            name = "legacy.md",
            relPath = "legacy.md",
            size = 9,
            rev = 1,
            contentHash = "old-legacy",
            editable = true,
        )
        val engine = SyncEngine(db, files) { null }

        val result = engine.pullChanges(client)

        assertEquals(listOf(1), client.batchSizes)
        assertEquals(1, client.metaCalls)
        assertEquals(0, client.downloadCalls)
        assertEquals(0, result.failed)
    }

    @Test
    fun batchResponsesAreChunkedAtTheHostLimit() = runBlocking {
        repeat(501) { index -> cache("bulk-$index", hash = "same-$index") }
        val client = FakeRefreshClient()
        repeat(501) { index ->
            client.items["bulk-$index"] = ok("bulk-$index", "same-$index", rev = 1)
        }
        val engine = SyncEngine(db, files) { null }

        val result = engine.pullChanges(client)

        assertEquals(listOf(500, 1), client.batchSizes)
        assertEquals(0, client.metaCalls)
        assertEquals(0, result.failed)
    }

    @Test
    fun batchTransportFailureDoesNotFallBackIntoARequestStorm() = runBlocking {
        cache("offline")
        val client = FakeRefreshClient()
        client.batchError = java.io.IOException("network down")
        val engine = SyncEngine(db, files) { null }

        val result = engine.pullChanges(client)

        assertEquals(listOf(1), client.batchSizes)
        assertEquals(0, client.metaCalls)
        assertEquals(0, client.downloadCalls)
        assertEquals(1, result.failed)
    }

    @Test
    fun draftsPendingOperationsAndConflictsAreNotAskedAboutOrOverwritten() = runBlocking {
        cache("draft")
        cache("pending")
        cache("conflict")
        db.draftDao().upsert(DraftEntity("draft", 1, "mine", 1))
        db.outboxDao().upsert(
            OutboxEntity(
                opId = "op-pending",
                fileId = "pending",
                baseRev = 1,
                content = "mine",
                hostHash = null,
                state = "QUEUED",
                attempts = 0,
                lastError = null,
                createdAt = 1,
            ),
        )
        db.conflictDao().insert(
            ConflictEntity(
                id = "conflict-row",
                fileId = "conflict",
                name = "conflict.md",
                localContent = "mine",
                localBaseRev = 1,
                hostRev = 2,
                hostHash = "host",
                reason = "test",
                createdAt = 1,
                resolvedAt = null,
            ),
        )
        val client = FakeRefreshClient()
        val engine = SyncEngine(db, files) { null }

        val result = engine.pullChanges(client)

        assertEquals(0, client.batchSizes.size)
        assertEquals(0, client.metaCalls)
        assertEquals(0, client.downloadCalls)
        assertEquals(0, result.failed)
    }

    @Test
    fun singleDocumentRefreshDistinguishesTransportFailureFromNoChange() = runBlocking {
        cache("offline", hash = "same-hash", rev = 2)
        val client = FakeRefreshClient()
        client.metaError = java.io.IOException("network down")
        val engine = SyncEngine(db, files) { null }

        val outcome = engine.refreshDocumentOutcome(client, "offline")

        assertEquals(SyncEngine.Refresh.FAILED, outcome)
        assertEquals(1, client.metaCalls)
    }

}
