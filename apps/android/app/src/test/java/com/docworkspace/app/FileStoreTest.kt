package com.docworkspace.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.FileStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Local-file safety rules that protect verified bytes during replacement. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun promoteMovesVerifiedBytesIntoPlace() {
        val files = FileStore(context)
        val target = File(files.cacheDir, "promote-normal.txt")
        val temp = files.tempFor(target)
        target.delete()
        temp.writeText("verified bytes")

        files.promote(temp, target)

        assertEquals("verified bytes", target.readText())
        assertFalse(temp.exists())
    }


    @Test
    fun failedVerifiedCopyPreservesThePreviousFile() {
        val files = FileStore(context)
        val target = File(files.cacheDir, "verified-copy-preserve.bin")
        val source = File(files.cacheDir, "verified-copy-source.bin")
        target.writeBytes(byteArrayOf(1, 2, 3))
        source.writeBytes(byteArrayOf(9, 8, 7))
        val wrongHash = "0".repeat(64)

        try {
            files.copyAtomicVerifiedSynced(source, target, wrongHash)
            fail("a mismatched copy must not promote")
        } catch (_: java.io.IOException) {
            // expected: refusal happens before the existing target is touched
        }

        assertTrue(target.isFile)
        assertEquals(3, target.readBytes().size)
        assertEquals(1, target.readBytes()[0].toInt())
    }

    @Test
    fun failedPromotionPreservesThePreviousFile() {        val files = FileStore(context)
        val target = File(files.cacheDir, "promote-preserve.txt")
        target.writeText("previous verified bytes")
        val missingTemp = files.tempFor(target)
        missingTemp.delete()

        try {
            files.promote(missingTemp, target)
            fail("a missing temporary file must not promote")
        } catch (_: java.io.IOException) {
            // expected: refusal happens before the existing target is touched
        }

        assertTrue(target.isFile)
        assertEquals("previous verified bytes", target.readText())
    }

    @Test
    fun partialDownloadScanSkipsVerifiedDocumentsWithoutLosingStagingEvidence() {
        val files = FileStore(context)
        val ordinary = File(files.cacheDir, "ordinary-verified.bin")
        val staging = File(files.cacheDir, ".01234567-89ab-cdef-0123-456789abcdef-note.txt.part")
        ordinary.writeBytes(byteArrayOf(1, 2, 3))
        staging.writeBytes(byteArrayOf(4, 5))

        val partials = files.contentInventory().partials

        assertEquals(1, partials.count { it.file.absolutePath == staging.absolutePath })
        assertEquals(2L, partials.first { it.file.absolutePath == staging.absolutePath }.bytes)
        assertFalse(partials.any { it.file.absolutePath == ordinary.absolutePath })
        ordinary.delete()
        staging.delete()
    }

    @Test
    fun contentFileSizesShareOnePassAndKeepZeroByteEvidence() {
        val files = FileStore(context)
        val zero = File(files.cacheDir, "size-map-zero.bin")
        val small = File(files.offlineDir, "size-map-small.bin")
        zero.writeBytes(byteArrayOf())
        small.writeBytes(byteArrayOf(1, 2, 3))

        val sizes = files.contentInventory().fileBytes

        assertTrue(sizes.containsKey(zero.absolutePath))
        assertEquals(0L, sizes[zero.absolutePath])
        assertEquals(3L, sizes[small.absolutePath])
        zero.delete()
        small.delete()
    }
}
