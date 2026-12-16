package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.data.Repository
import com.docworkspace.app.data.SecureStore
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RenameFailedCreateTest {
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

    private suspend fun insertFailedCreate(
        opId: String = "old-op",
        fileName: String = "taken.bin",
        payload: ByteArray? = byteArrayOf(1, 2, 3, 4),
        payloadSentBytes: Long = 0,
    ): OutboxEntity {
        var payloadPath = ""
        var payloadBytes = 0L
        var payloadSha256 = ""
        if (payload != null) {
            val file = files.payloadFile(opId)
            file.parentFile?.mkdirs()
            file.writeBytes(payload)
            payloadPath = file.absolutePath
            payloadBytes = payload.size.toLong()
            payloadSha256 = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        }
        val op = OutboxEntity(
            opId = opId,
            fileId = "new-file-id",
            baseRev = 0,
            content = if (payload == null) "text" else "",
            hostHash = null,
            state = "FAILED",
            attempts = 2,
            lastError = "a different file with that name already exists in the folder",
            createdAt = 10,
            lastAttemptAt = 20,
            kind = "create_file",
            rootId = "root",
            dirPath = "docs",
            fileName = fileName,
            payloadPath = payloadPath,
            payloadBytes = payloadBytes,
            payloadSha256 = payloadSha256,
            payloadSentBytes = payloadSentBytes,
        )
        db.outboxDao().upsert(op)
        return op
    }

    @Test
    fun renameCreatesFreshQueuedOperationWithoutCopyingPayloadAgain() = runBlocking {
        val op = insertFailedCreate()

        val result = repo.renameFailedCreate(op.opId, "free-name.bin")

        assertTrue(result.renamed)
        assertTrue(result.newOpId != null)
        assertNotEquals(op.opId, result.newOpId)
        assertNull(db.outboxDao().find(op.opId))
        val renamed = db.outboxDao().find(requireNotNull(result.newOpId))
        assertTrue(renamed != null)
        requireNotNull(renamed)
        assertEquals("free-name.bin", renamed.fileName)
        assertEquals("QUEUED", renamed.state)
        assertEquals(0, renamed.attempts)
        assertNull(renamed.lastError)
        assertEquals(0L, renamed.payloadSentBytes)
        assertEquals(op.payloadPath, renamed.payloadPath)
        assertEquals(op.payloadSha256, renamed.payloadSha256)
        assertEquals(byteArrayOf(1, 2, 3, 4).toList(), File(renamed.payloadPath).readBytes().toList())
    }

    @Test
    fun invalidOrCollidingNameLeavesOriginalFailedOperationUntouched() = runBlocking {
        val op = insertFailedCreate()
        db.outboxDao().upsert(
            op.copy(
                opId = "other-op",
                fileName = "other.bin",
                state = "QUEUED",
                payloadPath = "",
                payloadBytes = 0,
                payloadSha256 = "",
            ),
        )

        val invalid = repo.renameFailedCreate(op.opId, "bad/name.bin")
        val collision = repo.renameFailedCreate(op.opId, "OTHER.BIN")

        assertFalse(invalid.renamed)
        assertFalse(collision.renamed)
        val original = db.outboxDao().find(op.opId)
        assertTrue(original != null)
        assertEquals("taken.bin", original?.fileName)
        assertEquals("FAILED", original?.state)
    }

    @Test
    fun confirmedUploadBytesCannotBeRenamedIntoAFalseFreshStart() = runBlocking {
        val op = insertFailedCreate(payloadSentBytes = 2)

        val result = repo.renameFailedCreate(op.opId, "free-name.bin")

        assertFalse(result.renamed)
        assertTrue(result.reason.orEmpty().contains("already confirmed"))
        assertTrue(db.outboxDao().find(op.opId) != null)
    }

    @Test
    fun corruptedPayloadIsNotRenamedIntoANewOperation() = runBlocking {
        val op = insertFailedCreate()
        File(op.payloadPath).writeBytes(byteArrayOf(9, 9, 9, 9))

        val result = repo.renameFailedCreate(op.opId, "free-name.bin")

        assertFalse(result.renamed)
        assertTrue(result.reason.orEmpty().contains("saved bytes changed"))
        assertTrue(db.outboxDao().find(op.opId) != null)
    }
}
