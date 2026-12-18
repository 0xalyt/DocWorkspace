package com.docworkspace.app

import com.docworkspace.app.core.AccessibilityScale
import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilityScaleTest {
    @Test
    fun compactChromeKeepsNormalScaleUnchanged() {
        assertEquals(1f, AccessibilityScale.compensation(1f, 1.45f), 0.0001f)
        assertEquals(1f, AccessibilityScale.compensation(1.3f, 1.45f), 0.0001f)
    }

    @Test
    fun compactChromeCapsOnlyTheOverflowingPartOfLargeText() {
        assertEquals(0.725f, AccessibilityScale.compensation(2f, 1.45f), 0.0001f)
    }

    @Test
    fun invalidScaleEvidenceFallsBackToUnscaledText() {
        assertEquals(1f, AccessibilityScale.compensation(0f, 1.45f), 0.0001f)
        assertEquals(1f, AccessibilityScale.compensation(1.6f, 0f), 0.0001f)
    }
}
