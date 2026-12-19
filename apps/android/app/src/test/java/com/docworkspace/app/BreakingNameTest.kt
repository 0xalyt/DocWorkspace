package com.docworkspace.app

import com.docworkspace.app.ui.breakingName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BreakingNameTest {

    @Test
    fun hyphens_and_underscores_gain_break_opportunities() {
        val broken = breakingName("quarterly-report_final.md")
        assertEquals('​', broken[broken.indexOf('-') + 1])
        assertEquals('​', broken[broken.indexOf('_') + 1])
    }

    @Test
    fun visible_characters_are_unchanged() {
        val name = "quarterly-report_final.md"
        assertEquals(name, breakingName(name).replace("​", ""))
    }

    @Test
    fun plain_names_are_untouched() {
        assertEquals("notes.md", breakingName("notes.md"))
        assertFalse(breakingName("notes.md").contains('​'))
    }
}
