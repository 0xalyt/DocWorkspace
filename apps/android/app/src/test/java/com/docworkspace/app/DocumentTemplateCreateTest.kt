package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.Repository
import com.docworkspace.app.data.SecureStore
import java.io.File
import java.util.zip.ZipInputStream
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
class DocumentTemplateCreateTest {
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

    @Test
    fun officeAndPdfCreationQueuesRealTemplateBytesNotEmptyImpostors() = runBlocking {
        for ((name, requiredPart) in listOf(
            "blank.docx" to "word/document.xml",
            "blank.xlsx" to "xl/workbook.xml",
            "blank.pptx" to "ppt/presentation.xml",
        )) {
            val opId = repo.queueCreateFile("root", "", name, "")
            val op = db.outboxDao().all().single { it.opId == opId }
            assertTrue(op.payloadPath.isNotBlank())
            assertTrue(op.payloadBytes > 1_000)
            assertEquals(64, op.payloadSha256.length)
            val payload = File(op.payloadPath)
            assertEquals(op.payloadBytes, payload.length())
            val parts = mutableListOf<String>()
            ZipInputStream(payload.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    parts += entry.name
                }
            }
            assertTrue("$name must contain $requiredPart", requiredPart in parts)
        }

        val pdfOpId = repo.queueCreateFile("root", "", "blank.pdf", "")
        val pdfOp = db.outboxDao().all().single { it.opId == pdfOpId }
        val pdf = File(pdfOp.payloadPath).readBytes()
        assertTrue(pdf.size > 1_000)
        assertTrue(String(pdf, 0, 8, Charsets.US_ASCII).startsWith("%PDF-"))
    }

    @Test
    fun plainTextCreationStaysInTheUtf8OutboxPayload() = runBlocking {
        val opId = repo.queueCreateFile("root", "docs", "note.txt", "hello")
        val op = db.outboxDao().all().single { it.opId == opId }
        assertEquals("hello", op.content)
        assertEquals("", op.payloadPath)
        assertEquals("docs", op.dirPath)
    }
}
