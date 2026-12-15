package com.docworkspace.app

import com.docworkspace.app.core.DownloadProgressCodec
import com.docworkspace.app.core.LargeDownloadProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadProgressTest {
    private val progress = LargeDownloadProgress(
        confirmedBytes = 8_388_608,
        size = 83_886_080,
        rev = 7,
        contentHash = "b".repeat(64),
        sha256 = "a".repeat(64),
    )

    @Test
    fun progressRoundTripsExactly() {
        assertEquals(progress, DownloadProgressCodec.decode(DownloadProgressCodec.encode(progress)))
    }

    @Test
    fun malformedProgressIsNeverTrusted() {
        assertNull(DownloadProgressCodec.decode("8388608"))
        assertNull(DownloadProgressCodec.decode("v1\t-1\t10\t1\tb\ta"))
        assertNull(DownloadProgressCodec.decode("v1\t11\t10\t1\t${"b".repeat(64)}\t${"a".repeat(64)}"))
        assertNull(DownloadProgressCodec.decode("v1\t1\t10\t1\t\t${"a".repeat(64)}"))
        assertNull(DownloadProgressCodec.decode("v1\t1\t10\t1\t${"b".repeat(64)}\tshort"))
    }
}
