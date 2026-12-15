package com.docworkspace.app

import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.data.OutboxPayload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class OutboxPayloadTest {
    private fun op(payloadPath: String = "", payloadBytes: Long = 0) = OutboxEntity(
        opId = "op",
        fileId = "file",
        baseRev = 0,
        content = "text",
        hostHash = null,
        state = "QUEUED",
        attempts = 0,
        lastError = null,
        createdAt = 1,
        kind = "create_file",
        fileName = "import.bin",
        payloadPath = payloadPath,
        payloadBytes = payloadBytes,
    )

    @Test
    fun emptyPayloadPathKeepsExistingUtf8Behavior() {
        assertArrayEquals("text".toByteArray(Charsets.UTF_8), OutboxPayload.bytesFor(op()))
    }

    @Test
    fun binaryPayloadIsReadByteForByte() {
        val file = File.createTempFile("payload", ".bin")
        val bytes = byteArrayOf(0, 1, 2, -1, -128, 90)
        file.writeBytes(bytes)
        assertArrayEquals(bytes, OutboxPayload.bytesFor(op(file.absolutePath, bytes.size.toLong())))
        file.delete()
    }

    @Test
    fun changedBinaryPayloadIsRefusedRatherThanCorrupted() {
        val file = File.createTempFile("payload", ".bin")
        file.writeBytes(byteArrayOf(1, 2, 3))
        try {
            OutboxPayload.bytesFor(op(file.absolutePath, 4))
            fail("expected changed payload to be refused")
        } catch (error: IllegalStateException) {
            assertTrue(error.message.orEmpty().contains("changed"))
        } finally {
            file.delete()
        }
    }
}
