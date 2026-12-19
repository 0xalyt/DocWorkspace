package com.docworkspace.app

import com.docworkspace.app.core.RtfText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RtfTextTest {
    private fun writeRtf(content: String): File {
        val file = File.createTempFile("rtf-test", ".rtf")
        file.writeText(content)
        file.deleteOnExit()
        return file
    }

    @Test
    fun `document text survives while font and color metadata drop`() {
        val file = writeRtf("""{\rtf1\ansi{\fonttbl{\f0 Arial;}}{\colortbl;\red0\green0\blue0;}Hello amberfox\par Second line\par}""")
        val (text, truncated) = RtfText.extract(file, 4096)!!
        assertTrue(text.contains("Hello amberfox"))
        assertTrue(text.contains("Second line"))
        assertFalse(text.contains("Arial"))
        assertFalse(text.contains("red0"))
        assertFalse(truncated)
    }

    @Test
    fun `paragraph marks become newlines`() {
        val file = writeRtf("""{\rtf1 one\par two\par}""")
        val (text, _) = RtfText.extract(file, 4096)!!
        assertTrue(text.contains("one\ntwo"))
    }

    @Test
    fun `non-rtf bytes are rejected`() {
        val file = writeRtf("plain text, not rtf at all")
        assertNull(RtfText.extract(file, 4096))
    }

    @Test
    fun `honest truncation cap applies`() {
        val file = writeRtf("""{\rtf1 """ + "x".repeat(5000) + "}")
        val (text, truncated) = RtfText.extract(file, 100)!!
        assertEquals(100, text.length)
        assertTrue(truncated)
    }
}
