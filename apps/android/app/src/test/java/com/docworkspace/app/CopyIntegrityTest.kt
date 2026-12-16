package com.docworkspace.app

import com.docworkspace.app.core.CopyIntegrity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class CopyIntegrityTest {
    @Test
    fun copyAndHashStreamsExactBytesAndReportsSha256() {
        val bytes = ByteArray(200_000) { (it * 31 % 251).toByte() }
        val out = ByteArrayOutputStream()

        val result = CopyIntegrity.copyAndHash(ByteArrayInputStream(bytes), out)

        assertEquals(bytes.size.toLong(), result.bytes)
        assertEquals("fb1d8fabac622cd16fe7b9fb8bc6100515dc417bd56d036e496a49d4c20f63b8", result.sha256)
        org.junit.Assert.assertArrayEquals(bytes, out.toByteArray())
    }

    @Test
    fun hashMatchesTheSameBytesReadBack() {
        val bytes = "DocWorkspace\r\nbytes\u0000end".toByteArray()
        val out = ByteArrayOutputStream()
        val copied = CopyIntegrity.copyAndHash(ByteArrayInputStream(bytes), out)

        val readBack = CopyIntegrity.hash(ByteArrayInputStream(out.toByteArray()))

        assertEquals(copied.sha256, readBack)
    }
}
