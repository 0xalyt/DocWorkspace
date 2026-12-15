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
}
