package com.docworkspace.app

import com.docworkspace.app.ui.FileTypeFace
import com.docworkspace.app.ui.fileTypeFace
import org.junit.Assert.assertEquals
import org.junit.Test

class FileTypeFaceTest {
    @Test
    fun foldersArePlacesNotFormats() {
        assertEquals(FileTypeFace.FOLDER, fileTypeFace("anything.pdf", "pdf", isDir = true))
    }

    @Test
    fun capabilityWinsOverExtension() {
        assertEquals(FileTypeFace.SPREADSHEET, fileTypeFace("budget.xlsx", "spreadsheet", isDir = false))
        assertEquals(FileTypeFace.PRESENTATION, fileTypeFace("deck.pptx", "presentation", isDir = false))
        assertEquals(FileTypeFace.DOCUMENT, fileTypeFace("letter.docx", "word", isDir = false))
    }

    @Test
    fun extensionIsTheFallbackForUnknownCapabilities() {
        assertEquals(FileTypeFace.ARCHIVE, fileTypeFace("packed.zip", "binary", isDir = false))
        assertEquals(FileTypeFace.CODE, fileTypeFace("script.py", "binary", isDir = false))
    }

    @Test
    fun trulyUnknownIsQuiet() {
        assertEquals(FileTypeFace.OTHER, fileTypeFace("fixture.bin", "binary", isDir = false))
    }
}
