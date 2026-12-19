package com.docworkspace.app

import com.docworkspace.app.core.SpreadsheetRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpreadsheetRowsTest {
    @Test
    fun `parses tabbed rows into a padded grid`() {
        val rows = SpreadsheetRows.parse("Item\tCost\nHost migration\t1200\n")!!
        assertEquals(listOf("Item", "Cost"), rows[0])
        assertEquals(listOf("Host migration", "1200"), rows[1])
    }

    @Test
    fun `pads ragged rows to the widest row`() {
        val rows = SpreadsheetRows.parse("A\tB\tC\n1\t2\n")!!
        assertEquals(3, rows[1].size)
        assertEquals("", rows[1][2])
    }

    @Test
    fun `plain prose is not a spreadsheet`() {
        assertNull(SpreadsheetRows.parse("Meeting notes without any columns.\nSecond line.\n"))
    }

    @Test
    fun `a single column is not a spreadsheet`() {
        assertNull(SpreadsheetRows.parse("onlyonecolumn\nanotherrow\n"))
    }
}
