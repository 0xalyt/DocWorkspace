package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.OutboxEntity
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BinarySyncReconcileTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var files: FileStore
    private lateinit var engine: SyncEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        files = FileStore(context)
        engine = SyncEngine(db, files) { null }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun appliedBinaryReplaceWritesExactBytesProofAndRetiresPayload() = runBlocking {
        val fileId = "binary-reconcile-file"
        val originalCache = files.cacheFile(fileId, "deck.pptx")
        originalCache.writeBytes(byteArrayOf(1, 2, 3))
        db.cacheDao().upsert(
            CacheEntry(
                fileId = fileId,
                hostId = "host",
                rootId = "root",
                relPath = "deck.pptx",
                name = "deck.pptx",
                size = 3,
                rev = 4,
                contentHash = "old-host-hash",
                localPath = originalCache.absolutePath,
                cachedAt = 1,
                lastAccess = 1,
                pinned = false,
                pinReason = null,
                localSha256 = sha256(byteArrayOf(1, 2, 3)),
            ),
        )
        val edited = byteArrayOf(0, -1, 8, 9, 42)
        val payload = files.payloadFile("binary-op")
        payload.writeBytes(edited)
        val op = OutboxEntity(
            opId = "binary-op",
            fileId = fileId,
            baseRev = 4,
            content = "",
            hostHash = null,
            state = "ACKNOWLEDGED",
            attempts = 1,
            lastError = null,
            createdAt = 1,
            kind = "replace_content",
            fileName = "deck.pptx",
            payloadPath = payload.absolutePath,
            payloadBytes = edited.size.toLong(),
            payloadSha256 = sha256(edited),
        )
        db.outboxDao().upsert(op)

        engine.reconcile(op, newRev = 5, hash = "new-host-hash", hostHash = null)

        val entry = db.cacheDao().find(fileId)
        assertTrue(entry != null)
        requireNotNull(entry)
        assertEquals(edited.toList(), File(entry.localPath).readBytes().toList())
        assertEquals(5, entry.rev)
        assertEquals("new-host-hash", entry.contentHash)
        assertEquals(sha256(edited), entry.localSha256)
        assertTrue(entry.acknowledged)
        assertEquals(null, db.outboxDao().find("binary-op"))
        assertFalse(payload.exists())
    }
    @Test
    fun keepBothCopiesBinaryBytesWithoutDecodingThemAsText() = runBlocking {
        val edited = byteArrayOf(0, -1, 8, 9, 42)
        val payload = files.payloadFile("conflict-binary-op")
        payload.writeBytes(edited)
        val conflict = com.docworkspace.app.data.ConflictEntity(
            id = "conflict-binary",
            fileId = "binary-conflict-file",
            name = "deck.pptx",
            localContent = "",
            localBaseRev = 4,
            hostRev = 5,
            hostHash = "host",
            reason = "BASE_REV_MISMATCH",
            createdAt = 1,
            resolvedAt = null,
            localPayloadPath = payload.absolutePath,
            localPayloadBytes = edited.size.toLong(),
            localPayloadSha256 = sha256(edited),
        )

        // No host is paired in this unit test, so the resolution itself cannot
        // complete. The byte-copy half still must already be exact; it must not
        // pass through a UTF-8 string or lossy text preview path.
        val completed = engine.keepBoth(conflict)

        assertFalse(completed)
        val copies = files.localCopies()
        assertEquals(1, copies.size)
        assertEquals(edited.toList(), copies.single().readBytes().toList())
        assertTrue(copies.single().name.endsWith(".pptx"))
        assertTrue(payload.isFile)
    }

}
