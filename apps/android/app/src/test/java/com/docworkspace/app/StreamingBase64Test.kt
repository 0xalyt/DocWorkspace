package com.docworkspace.app

import com.docworkspace.app.net.base64EncodedLength
import com.docworkspace.app.net.writeFileAsBase64
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.Base64
import kotlin.random.Random
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamingBase64Test {
    @Test
    fun encodedLengthMatchesBase64Rules() {
        assertEquals(0, base64EncodedLength(0))
        assertEquals(4, base64EncodedLength(1))
        assertEquals(4, base64EncodedLength(2))
        assertEquals(4, base64EncodedLength(3))
        assertEquals(8, base64EncodedLength(4))
    }

    @Test
    fun streamedChunksReproduceEveryByteExactly() {
        val bytes = Random(42).nextBytes(149_001)
        val file = File.createTempFile("stream-payload", ".bin")
        file.writeBytes(bytes)
        try {
            val sink = Buffer()
            writeFileAsBase64(file, sink)
            val encoded = sink.readUtf8()
            assertEquals(base64EncodedLength(bytes.size.toLong()), encoded.length.toLong())
            assertArrayEquals(bytes, Base64.getDecoder().decode(encoded))
        } finally {
            file.delete()
        }
    }

    @Test
    fun emptyFileProducesEmptyString() {
        val file = File.createTempFile("stream-empty", ".bin")
        try {
            val sink = Buffer()
            writeFileAsBase64(file, sink)
            assertEquals("", sink.readUtf8())
        } finally {
            file.delete()
        }
    }
}
