package com.docworkspace.app

import com.docworkspace.app.core.ZipListing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipListingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun writeZip(entries: List<Pair<String, ByteArray>>): java.io.File {
        val file = folder.newFile("sample.zip")
        ZipOutputStream(file.outputStream()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/")) out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    @Test
    fun `lists names sizes and folders as recorded`() {
        val file = writeZip(
            listOf(
                "notes/" to ByteArray(0),
                "notes/todo.txt" to "hello".toByteArray(),
                "read me.md" to ByteArray(19),
            ),
        )
        val listing = ZipListing.list(file)!!
        assertEquals(3, listing.entryCount)
        assertFalse(listing.shortened)
        assertTrue(listing.entries[0].isDir)
        assertEquals("notes/todo.txt", listing.entries[1].path)
        assertEquals(5L, listing.entries[1].size)
        assertEquals(24L, listing.totalSize)
    }

    @Test
    fun `damaged bytes return null rather than a wrong listing`() {
        val file = folder.newFile("broken.zip")
        file.writeBytes("not remotely a zip".toByteArray())
        assertNull(ZipListing.list(file))
    }
}
