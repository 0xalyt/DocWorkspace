package com.docworkspace.app

import com.docworkspace.app.core.NewItemName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A name accepted here must be one the PC will accept, or an offline create
 * would be queued and then rejected hours later.
 */
class NewItemNameTest {

    @Test
    fun extensionsAreComposedWithoutDoublingDots() {
        assertEquals("Report.pdf", NewItemName.compose("Report", ".pdf", ""))
        assertEquals("Report.txt", NewItemName.compose("Report", "txt", ""))
        assertEquals("archive.tar.gz", NewItemName.compose("archive.tar", "gz", ""))
        assertEquals("Notes", NewItemName.compose("Notes", "", ""))
        assertEquals("Notes", NewItemName.compose("Notes", "custom", "  "))
        assertEquals("Slides.key", NewItemName.compose("Slides", "custom", "key"))
    }

    @Test
    fun windowsForbiddenCharactersAreRejected() {
        listOf("a:b.txt", "what?.md", "a|b", "quote\".txt", "slash/name.txt", "back\\slash").forEach {
            assertNotNull("$it must be rejected", NewItemName.problem(it, false))
        }
    }

    @Test
    fun trailingDotsAndSpacesAreRejected() {
        assertNotNull(NewItemName.problem("Report.", false))
        assertNotNull(NewItemName.problem("Report ", false))
    }

    @Test
    fun reservedDeviceNamesAreRejected() {
        assertNotNull(NewItemName.problem("CON.txt", false))
        assertNotNull(NewItemName.problem("lpt1.log", false))
        assertNull(NewItemName.problem("CONSOLE.txt", false))
    }

    @Test
    fun ordinaryNamesAndFoldersPass() {
        assertNull(NewItemName.problem("Report 2026.11.pdf", false))
        assertNull(NewItemName.problem("Invoices", true))
        assertNull(NewItemName.problem("Notes", false))
        assertNull(NewItemName.problem(".gitignore", false))
    }
}
