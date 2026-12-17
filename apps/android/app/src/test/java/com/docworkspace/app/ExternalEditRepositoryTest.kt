package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.core.ExternalEditPolicy
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.Repository
import com.docworkspace.app.data.SecureStore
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
class ExternalEditRepositoryTest {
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
        repo = Repository(context, db, files, SecureStore(context), tokenForHost = { "token" })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun verifiedCache(bytes: ByteArray): CacheEntry {
        val target = files.cacheFile("file-1", "budget.xlsx")
        target.writeBytes(bytes)
        val entry = CacheEntry(
            fileId = "file-1",
            hostId = "host",
            rootId = "root",
            relPath = "docs/budget.xlsx",
            name = "budget.xlsx",
            size = bytes.size.toLong(),
            rev = 7,
            contentHash = "host-hash",
            localPath = target.absolutePath,
            cachedAt = 1,
            lastAccess = 1,
            pinned = false,
            pinReason = null,
            localSha256 = sha256(bytes),
        )
        runBlocking { db.cacheDao().upsert(entry) }
        return entry
    }

    @Test
    fun stagingCopiesVerifiedBytesAndQueueMovesOwnershipAtomically() = runBlocking {
        val original = byteArrayOf(1, 2, 3, 4, 0, -1)
        verifiedCache(original)

        val started = repo.beginExternalEdit("file-1", "budget.xlsx").getOrThrow()
        assertFalse(started.alreadyExisted)
        assertEquals(ExternalEditPolicy.STATE_OPEN, started.edit.state)
        assertEquals(original.toList(), File(started.edit.stagingPath).readBytes().toList())

        val edited = byteArrayOf(9, 8, 7, 0, -1)
        File(started.edit.stagingPath).writeBytes(edited)
        val reopened = repo.beginExternalEdit("file-1", "budget.xlsx").getOrThrow()
        assertTrue(reopened.alreadyExisted)
        assertEquals(edited.toList(), File(reopened.edit.stagingPath).readBytes().toList())

        val scanned = repo.refreshExternalEdits().single()
        assertEquals(ExternalEditPolicy.STATE_CHANGED, scanned.state)
        assertEquals(sha256(edited), scanned.lastSha256)

        val opId = repo.queueExternalEdit("file-1").getOrThrow()
        assertEquals(null, db.externalEditDao().find("file-1"))
        val op = db.outboxDao().find(opId)
        assertTrue(op != null)
        requireNotNull(op)
        assertEquals("replace_content", op.kind)
        assertEquals(7, op.baseRev)
        assertTrue(op.payloadPath != started.edit.stagingPath)
        assertEquals(edited.size.toLong(), op.payloadBytes)
        assertEquals(sha256(edited), op.payloadSha256)
        assertEquals(edited.toList(), File(op.payloadPath).readBytes().toList())
        assertFalse("the mutable handoff copy is retired after the frozen payload exists", File(started.edit.stagingPath).exists())
    }

    @Test
    fun unchangedSessionHasNothingToSendAndDiscardRemovesOnlyStaging() = runBlocking {
        val original = byteArrayOf(5, 6, 7)
        val cached = verifiedCache(original)
        val started = repo.beginExternalEdit("file-1", "budget.xlsx").getOrThrow()

        assertTrue(repo.queueExternalEdit("file-1").isFailure)
        assertTrue(db.outboxDao().all().isEmpty())
        assertTrue(repo.discardExternalEdit("file-1"))
        assertEquals(null, db.externalEditDao().find("file-1"))
        assertFalse(File(started.edit.stagingPath).exists())
        assertEquals(original.toList(), File(cached.localPath).readBytes().toList())
    }

    @Test
    fun corruptCachedCopyIsRefusedBeforeCreatingAStagingSession() = runBlocking {
        val original = byteArrayOf(1, 2, 3)
        val cached = verifiedCache(original)
        File(cached.localPath).writeBytes(byteArrayOf(9, 9, 9))

        val result = repo.beginExternalEdit("file-1", "budget.xlsx")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("no longer matches") == true)
        assertEquals(null, db.externalEditDao().find("file-1"))
        assertFalse(files.externalEditFile("file-1", "budget.xlsx").exists())
    }

    @Test
    fun missingStagingIsVisibleAndNeverQueued() = runBlocking {
        verifiedCache(byteArrayOf(1, 2, 3))
        val started = repo.beginExternalEdit("file-1", "budget.xlsx").getOrThrow()
        File(started.edit.stagingPath).writeBytes(byteArrayOf(4, 5, 6))
        File(started.edit.stagingPath).delete()

        val scanned = repo.refreshExternalEdits().single()

        assertEquals(ExternalEditPolicy.STATE_MISSING, scanned.state)
        assertTrue(repo.queueExternalEdit("file-1").isFailure)
        assertTrue(db.outboxDao().all().isEmpty())
        assertTrue(db.externalEditDao().find("file-1") != null)
    }
}
