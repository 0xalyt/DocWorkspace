package com.docworkspace.app

import com.docworkspace.app.core.DocumentTemplates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentTemplatesTest {
    @Test
    fun realBlankTemplatesCoverOfficeAndPdfCaseInsensitiveExtensions() {
        assertEquals("templates/blank.docx", DocumentTemplates.assetForName("Report.DOCX"))
        assertEquals("templates/blank.xlsx", DocumentTemplates.assetForName("Budget.xlsx"))
        assertEquals("templates/blank.pptx", DocumentTemplates.assetForName("Talk.pptx"))
        assertEquals("templates/blank.pdf", DocumentTemplates.assetForName("Blank.pdf"))
        assertNull(DocumentTemplates.assetForName("notes.txt"))
        assertNull(DocumentTemplates.assetForName("README"))
    }
}
