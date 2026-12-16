package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.IncomingShareEntity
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
class IncomingShareRepositoryTest {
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

    private fun stage(batchId: String = "batch", name: String = "photo.jpg", bytes: ByteArray = byteArrayOf(1, 2, 3, 4)): IncomingShareEntity {
        val opId = "op-$name"
        val payload = files.payloadFile(opId)
        payload.parentFile?.mkdirs()
        payload.writeBytes(bytes)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val row = IncomingShareEntity(
            opId = opId,
            batchId = batchId,
            name = name,
            sizeBytes = bytes.size.toLong(),
            sha256 = sha256,
            payloadPath = payload.absolutePath,
            createdAt = 1,
            position = 0,
        )
        runBlocking { db.incomingShareDao().upsertAll(listOf(row)) }
        return row
    }

    @Test
    fun queueMovesStagedBytesIntoDurableCreateOperation() = runBlocking {
        val row = stage(bytes = "shared bytes".toByteArray())

        val report = repo.queueIncomingShareBatch(row.batchId, "root", "Docs")

        assertEquals(1, report.queued)
        assertEquals(0, report.kept.size)
        assertTrue(repo.incomingShareAlreadyHandled(row.batchId))
        assertEquals(emptyList<IncomingShareEntity>(), db.incomingShareDao().all())
        val op = db.outboxDao().find(row.opId)
        assertTrue(op != null)
        requireNotNull(op)
        assertEquals("root", op.rootId)
        assertEquals("Docs", op.dirPath)
        assertEquals(row.name, op.fileName)
        assertEquals(row.payloadPath, op.payloadPath)
        assertEquals(row.sizeBytes, op.payloadBytes)
        assertEquals(row.sha256, op.payloadSha256)
        assertEquals("shared bytes", File(op.payloadPath).readText())
    }

    @Test
    fun queueRefusesCorruptStagedBytesWithoutDestroyingEvidence() = runBlocking {
        val row = stage(bytes = byteArrayOf(1, 2, 3, 4))
        File(row.payloadPath).writeBytes(byteArrayOf(9, 9, 9, 9))

        val report = repo.queueIncomingShareBatch(row.batchId, "root", "")

        assertEquals(0, report.queued)
        assertEquals(1, report.kept.size)
        assertTrue(report.kept.first().reason.contains("changed"))
        assertEquals(1, db.incomingShareDao().all().size)
        assertEquals(null, db.outboxDao().find(row.opId))
        assertTrue(File(row.payloadPath).isFile)
    }

    @Test
    fun queueKeepsRowsThatCollideWithPendingCreate() = runBlocking {
        val row = stage(name = "already.pdf")
        db.outboxDao().upsert(
            com.docworkspace.app.data.OutboxEntity(
                opId = "existing",
                fileId = "file",
                baseRev = 0,
                content = "",
                hostHash = null,
                state = "QUEUED",
                attempts = 0,
                lastError = null,
                createdAt = 1,
                kind = "create_file",
                rootId = "root",
                dirPath = "",
                fileName = "already.pdf",
            ),
        )

        val report = repo.queueIncomingShareBatch(row.batchId, "root", "")

        assertEquals(0, report.queued)
        assertEquals(1, report.kept.size)
        assertEquals(1, db.incomingShareDao().all().size)
        assertEquals(null, db.outboxDao().find(row.opId))
    }

    @Test
    fun discardRemovesOnlyUnqueuedStagedBytes() = runBlocking {
        val row = stage()

        val discarded = repo.discardIncomingShareBatch(row.batchId)

        assertEquals(1, discarded)
        assertTrue(repo.incomingShareAlreadyHandled(row.batchId))
        assertEquals(emptyList<IncomingShareEntity>(), db.incomingShareDao().all())
        assertFalse(File(row.payloadPath).exists())
        assertEquals(null, db.outboxDao().find(row.opId))
    }
}
