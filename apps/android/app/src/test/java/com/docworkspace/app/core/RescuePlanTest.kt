package com.docworkspace.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RescuePlanTest {

    @Test
    fun `safe relative keeps ordinary paths`() {
        assertEquals("Documents/project-brief.txt", RescuePlan.safeRelative("Documents/project-brief.txt", "x"))
    }

    @Test
    fun `safe relative strips traversal`() {
        val out = RescuePlan.safeRelative("../../etc/passwd", "fallback")
        assertFalse(out.contains(".."))
        assertFalse(out.startsWith("/"))
    }

    @Test
    fun `safe relative uses fallback when nothing remains`() {
        assertEquals("fallback", RescuePlan.safeRelative("../..", "fallback"))
    }

    @Test
    fun `unsent name sits beside the original`() {
        assertEquals("Documents/project-brief.unsent.txt", RescuePlan.unsentName("Documents/project-brief.txt"))
    }

    @Test
    fun `unsent name handles extensionless files`() {
        assertEquals("Documents/notes.unsent.txt", RescuePlan.unsentName("Documents/notes"))
    }

    @Test
    fun `empty drafts carry no unsent work`() {
        assertFalse(RescuePlan.draftHasUnsentWork(""))
        assertTrue(RescuePlan.draftHasUnsentWork("an edit"))
    }
}
