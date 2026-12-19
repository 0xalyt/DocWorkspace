package com.docworkspace.app

import com.docworkspace.app.core.Capabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilitiesTest {

    @Test
    fun knownFormatsMapToHonestFamilies() {
        assertEquals("markdown", Capabilities.forName("notes/readme.MD"))
        assertEquals("pdf", Capabilities.forName("report.pdf"))
        assertEquals("word", Capabilities.forName("letter.docx"))
        assertEquals("spreadsheet", Capabilities.forName("budget.xlsx"))
        assertEquals("presentation", Capabilities.forName("deck.pptx"))
        assertEquals("image", Capabilities.forName("shot.WEBP"))
        assertEquals("json", Capabilities.forName("data.json"))
        assertEquals("xml", Capabilities.forName("feed.xml"))
        assertEquals("text", Capabilities.forName("plain.txt"))
        assertEquals("binary", Capabilities.forName("archive.qqq"))
    }

    @Test
    fun unknownExtensionIsStillVisibleAsAFile() {
        val capability = Capabilities.forName("backup.qqq")
        assertEquals("File", Capabilities.label(capability))
        assertEquals("Open in another app", Capabilities.actionLabel(capability))
        assertFalse(Capabilities.canEditInApp(capability, 10))
    }

    @Test
    fun filesWithoutExtensionAreTreatedAsText() {
        assertEquals("text", Capabilities.forName("README"))
        assertTrue(Capabilities.canEditInApp("text", 500))
    }

    @Test
    fun pdfIsViewableButNeverEditableInApp() {
        assertFalse(Capabilities.canEditInApp("pdf", 1000))
        assertEquals("View", Capabilities.actionLabel("pdf"))
    }

    @Test
    fun readOnlyMediaAndDocumentsAreViewableInAppButNotEditable() {
        listOf("pdf", "image", "audio", "video").forEach { capability ->
            assertTrue(Capabilities.canViewInApp(capability))
            assertFalse(Capabilities.canEditInApp(capability, 1000))
        }
        assertFalse(Capabilities.canViewInApp("word"))
    }

    @Test
    fun largeTextIsReadOnly() {
        assertTrue(Capabilities.canEditInApp("markdown", 100_000))
        assertFalse(Capabilities.canEditInApp("markdown", Capabilities.MAX_EDITABLE_BYTES + 1))
    }

    @Test
    fun hostCapabilityWinsWhenPresent() {
        assertEquals("markdown", Capabilities.resolve("markdown", "strange.name"))
        assertEquals("pdf", Capabilities.resolve("", "report.pdf"))
    }

    @Test
    fun externalMimeNeverReturnsAWildcard() {
        assertEquals("application/pdf", Capabilities.externalMime("pdf", "application/pdf", "a.pdf"))
        assertEquals("application/pdf", Capabilities.externalMime("pdf", "", "a.pdf"))
        assertEquals("text/plain", Capabilities.externalMime("text", "text/plain", "a.txt"))
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            Capabilities.externalMime("word", "application/octet-stream", "a.docx"),
        )
    }

    @Test
    fun unicodeAndLongNamesKeepTheirExtension() {
        assertEquals("markdown", Capabilities.forName("mémo — résumé (final) v2.md"))
        assertEquals("md", Capabilities.extension("mémo — résumé (final) v2.md"))
    }

    @Test
    fun officeXmlDocumentsAreTextPreviewableWithinTheHostCeiling() {
        listOf("report.docx", "budget.xlsx", "deck.pptx").forEach { name ->
            assertTrue(Capabilities.canTextPreview(name, 100_000))
        }
        // Legacy Office formats have no host extraction path.
        assertFalse(Capabilities.canTextPreview("report.doc", 100_000))
        assertFalse(Capabilities.canTextPreview("budget.xls", 100_000))
        assertFalse(Capabilities.canTextPreview("deck.ppt", 100_000))
        assertFalse(Capabilities.canTextPreview("notes.rtf", 100_000))
        // Above the host's 32 MiB extraction ceiling there is no indexed text.
        assertFalse(
            Capabilities.canTextPreview("report.docx", Capabilities.MAX_TEXT_PREVIEW_BYTES + 1),
        )
        // PDFs preview through the page renderer, not the text path.
        assertFalse(Capabilities.canTextPreview("report.pdf", 100_000))
    }

    @Test
    fun previewableOfficeFilesAdvertiseTheInAppPreview() {
        assertEquals(
            "Preview text or open elsewhere",
            Capabilities.actionLabel("word", "report.docx", 100_000),
        )
        // A legacy .doc still only hands off to another app.
        assertEquals("Open in another app", Capabilities.actionLabel("word", "report.doc", 100_000))
    }
}
