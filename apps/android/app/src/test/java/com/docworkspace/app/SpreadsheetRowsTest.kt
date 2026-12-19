package com.docworkspace.app

import com.docworkspace.app.core.SpreadsheetRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SpreadsheetRowsTest {
    @Test
    fun `parses tabbed rows into a padded grid`() {
        val rows = SpreadsheetRows.parseSections("Item\tCost\nHost migration\t1200\n")!!.single().rows
        assertEquals(listOf("Item", "Cost"), rows[0])
        assertEquals(listOf("Host migration", "1200"), rows[1])
    }

    @Test
    fun `pads ragged rows to the widest row`() {
        val rows = SpreadsheetRows.parseSections("A\tB\tC\n1\t2\n")!!.single().rows
        assertEquals(3, rows[1].size)
        assertEquals("", rows[1][2])
    }

    @Test
    fun `plain prose is not a spreadsheet`() {
        assertNull(SpreadsheetRows.parseSections("Meeting notes without any columns.\nSecond line.\n"))
    }

    @Test
    fun `marked sheets become titled sections`() {
        val sections = SpreadsheetRows.parseSections("\u0001Budget\nItem\tCost\nHost\t1200\n\u0001Travel\nItem\tCost\nFlight\t300\n")!!
        assertEquals(2, sections.size)
        assertEquals("Budget", sections[0].title)
        assertEquals("Travel", sections[1].title)
        assertEquals(listOf("Flight", "300"), sections[1].rows[1])
    }

    @Test
    fun `a single column is not a spreadsheet`() {
        assertNull(SpreadsheetRows.parseSections("onlyonecolumn\nanotherrow\n"))
    }

    @Test
    fun `marked sections split slides from their captions`() {
        val text = "\u0001Slide 1\nMigration timeline\nPhase one finishes in March.\n\u0001Slide 2\nBudget review\nHosting costs drop.\n"
        val sections = SpreadsheetRows.parseMarkedSections(text)
        assertNotNull(sections)
        assertEquals(2, sections!!.size)
        assertEquals("Slide 1", sections[0].title)
        assertEquals(listOf("Migration timeline", "Phase one finishes in March."), sections[0].lines)
        assertEquals("Slide 2", sections[1].title)
    }

    @Test
    fun `unmarked text has no marked sections`() {
        assertNull(SpreadsheetRows.parseMarkedSections("plain document text\nwith lines\n"))
    }
}
