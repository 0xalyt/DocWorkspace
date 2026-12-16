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
    fun failedPromotionPreservesThePreviousFile() {
        val files = FileStore(context)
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
}
