package com.docworkspace.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class PartialDownloadNameTest {
    @Test
    fun hidesTheInternalFileIdPrefix() {
        assertEquals(
            "video.bin",
            PartialDownloadName.displayName(".12345678-1234-1234-1234-123456789abc-video.bin.part"),
        )
    }

    @Test
    fun keepsUnexpectedNamesUnderstandable() {
        assertEquals("unfinished", PartialDownloadName.displayName(".unfinished.part"))
    }
}
