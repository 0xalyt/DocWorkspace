package com.docworkspace.app

import com.docworkspace.app.core.VersionPreviewPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionPreviewPolicyTest {
    @Test
    fun exactLimitIsNotDescribedAsTruncated() {
        val text = "x".repeat(VersionPreviewPolicy.CHARACTER_LIMIT)
        assertEquals(text, VersionPreviewPolicy.visibleText(text))
        assertFalse(VersionPreviewPolicy.isTruncated(text))
    }

    @Test
    fun overLimitPreviewIsCappedAndTruthful() {
        val text = "x".repeat(VersionPreviewPolicy.CHARACTER_LIMIT + 1)
        assertEquals(VersionPreviewPolicy.CHARACTER_LIMIT, VersionPreviewPolicy.visibleText(text).length)
        assertTrue(VersionPreviewPolicy.isTruncated(text))
    }
}
