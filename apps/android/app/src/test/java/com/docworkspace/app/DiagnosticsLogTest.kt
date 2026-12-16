package com.docworkspace.app

import com.docworkspace.app.core.DiagnosticsLog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsLogTest {
    private fun tempDir(name: String): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "dw-diagnostics-$name-${System.nanoTime()}")
        dir.mkdirs()
        return dir
    }

    @Test
    fun rotationKeepsBoundedGenerations() {
        val dir = tempDir("rotation")
        repeat(700) { index ->
            DiagnosticsLog.append(dir, "test", "event $index " + "x".repeat(220), now = index.toLong())
        }
        val current = File(dir, DiagnosticsLog.CURRENT_LOG)
        assertTrue(current.length() <= DiagnosticsLog.MAX_LOG_BYTES)
        assertTrue(File(dir, "${DiagnosticsLog.CURRENT_LOG}.1").isFile)
        assertFalse(File(dir, "${DiagnosticsLog.CURRENT_LOG}.4").exists())
        dir.deleteRecursively()
    }

    @Test
    fun redactionRemovesTokensAndAbsolutePaths() {
        val redacted = DiagnosticsLog.redact(
            "copy C:\\Users\\Garv\\Documents\\secret file.txt failed; token=abc123456789 and /home/garv/private/file.txt",
        )
        assertFalse(redacted.contains("Garv"))
        assertFalse(redacted.contains("abc123456789"))
        assertTrue(redacted.contains("[redacted-path]"))

        val tokenOnly = DiagnosticsLog.redact("token=abc123456789")
        assertTrue(tokenOnly.contains("[redacted-token]"))
        assertFalse(tokenOnly.contains("abc123456789"))
    }

    @Test
    fun aSingleHugeEventIsCapped() {
        val dir = tempDir("huge")
        DiagnosticsLog.append(dir, "panic", "x".repeat(100_000))
        val event = DiagnosticsLog.readRecent(dir).single()
        assertTrue(event.message.length < 17_000)
        assertTrue(event.message.endsWith("…[truncated]"))
        assertTrue(File(dir, DiagnosticsLog.CURRENT_LOG).length() < DiagnosticsLog.MAX_LOG_BYTES)
        dir.deleteRecursively()
    }

    @Test
    fun recentEventsAreOldestToNewestAndBounded() {
        val dir = tempDir("recent")
        repeat(12) { DiagnosticsLog.append(dir, "test", "event $it", now = it.toLong()) }
        val events = DiagnosticsLog.readRecent(dir, limit = 5)
        assertEquals(5, events.size)
        assertEquals("event 7", events.first().message)
        assertEquals("event 11", events.last().message)
        dir.deleteRecursively()
    }
}
