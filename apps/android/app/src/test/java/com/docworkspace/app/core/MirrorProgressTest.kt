package com.docworkspace.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class MirrorProgressTest {
    @Test
    fun byteProgressWinsOverFileCount() {
        assertEquals(0.25f, MirrorProgress.fraction(75, 300, 6, 10), 0.0001f)
    }

    @Test
    fun fileCountIsOnlyTheEmptyShareFallback() {
        assertEquals(0.5f, MirrorProgress.fraction(0, 0, 1, 2), 0.0001f)
        assertEquals(0f, MirrorProgress.fraction(0, 0, 0, 0), 0.0001f)
    }

    @Test
    fun remainingProgressNeverGoesNegative() {
        assertEquals(4602, MirrorProgress.remainingFiles(12379, 16981))
        assertEquals(0, MirrorProgress.remainingFiles(12, 10))
        assertEquals(2048L, MirrorProgress.remainingBytes(1024, 3072))
        assertEquals(0L, MirrorProgress.remainingBytes(40, 30))
    }
}
