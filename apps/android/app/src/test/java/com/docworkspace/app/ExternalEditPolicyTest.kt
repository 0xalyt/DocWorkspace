package com.docworkspace.app

import com.docworkspace.app.core.ExternalEditPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalEditPolicyTest {
    @Test
    fun opaqueDocumentsWithinSingleRequestLimitCanWriteBack() {
        assertTrue(ExternalEditPolicy.canWriteBack("word", 1024))
        assertTrue(ExternalEditPolicy.canWriteBack("spreadsheet", 1024))
        assertTrue(ExternalEditPolicy.canWriteBack("binary", ExternalEditPolicy.MAX_WRITE_BACK_BYTES))
        assertFalse(ExternalEditPolicy.canWriteBack("markdown", 1024))
        assertFalse(ExternalEditPolicy.canWriteBack("word", ExternalEditPolicy.MAX_WRITE_BACK_BYTES + 1))
    }

    @Test
    fun stagingStateIsDerivedFromBytesNotOptimism() {
        assertEquals(ExternalEditPolicy.STATE_MISSING, ExternalEditPolicy.state(false, "aa", "aa"))
        assertEquals(ExternalEditPolicy.STATE_CHANGED, ExternalEditPolicy.state(true, "aa", "bb"))
        assertEquals(ExternalEditPolicy.STATE_OPEN, ExternalEditPolicy.state(true, "aa", "AA"))
        assertTrue(ExternalEditPolicy.changed(ExternalEditPolicy.STATE_CHANGED))
        assertFalse(ExternalEditPolicy.changed(ExternalEditPolicy.STATE_OPEN))
    }
}
