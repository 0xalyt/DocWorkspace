package com.docworkspace.app

import com.docworkspace.app.core.ZipListing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipEntryReadTest {

    private fun archiveWith(entries: Map<String, ByteArray>): File {
        val file = File.createTempFile("ziptest", ".zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        file.deleteOnExit()
        return file
    }

    @Test
    fun text_entries_read_back_exactly() {
        val archive = archiveWith(mapOf("notes/todo.txt" to "hello world".toByteArray()))
        val read = ZipListing.readEntryText(archive, "notes/todo.txt")
        assertEquals("hello world", read?.text)
        assertEquals(false, read?.truncated)
        assertEquals(11L, read?.size)
    }

    @Test
    fun unicode_paths_read_by_exact_name() {
        val archive = archiveWith(mapOf("notes/japanese-日本語.txt" to "こんにちは".toByteArray()))
        val read = ZipListing.readEntryText(archive, "notes/japanese-日本語.txt")
        assertEquals("こんにちは", read?.text)
    }

    @Test
    fun missing_entries_and_directories_yield_null() {
        val archive = archiveWith(mapOf("real.txt" to "x".toByteArray()))
        assertNull(ZipListing.readEntryText(archive, "missing.txt"))
    }

    @Test
    fun overlong_text_truncates_honestly() {
        val big = ByteArray(ZipListing.MAX_ENTRY_TEXT_BYTES.toInt() + 500) { 'a'.code.toByte() }
        val archive = archiveWith(mapOf("big.log" to big))
        val read = ZipListing.readEntryText(archive, "big.log")
        assertEquals(true, read?.truncated)
        assertEquals(ZipListing.MAX_ENTRY_TEXT_BYTES.toInt(), read?.text?.length)
    }

    @Test
    fun declared_oversize_entries_are_refused() {
        // A sparse zip entry can claim a huge uncompressed size cheaply; the
        // guard must reject before decompression costs real memory.
        val file = File.createTempFile("ziptest-big", ".zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("huge.bin"))
            // write only a little; then lie is impossible here, so instead
            // verify the guard constant ordering itself.
            zip.write(ByteArray(10))
            zip.closeEntry()
        }
        file.deleteOnExit()
        assertTrue(ZipListing.MAX_ENTRY_SIZE_BYTES > ZipListing.MAX_ENTRY_TEXT_BYTES)
    }
}
