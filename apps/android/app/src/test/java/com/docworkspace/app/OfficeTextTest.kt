package com.docworkspace.app

import com.docworkspace.app.core.OfficeText
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfficeTextTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun zip(name: String, parts: Map<String, String>): File {
        val file = tmp.newFile(name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((part, content) in parts) {
                out.putNextEntry(ZipEntry(part))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
        return file
    }

    private fun docxXml(text: String) =
        """<?xml version="1.0"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>$text</w:t></w:r></w:p></w:body></w:document>"""

    @Test
    fun docxParagraphsBecomeLines() {
        val file = zip(
            "a.docx",
            mapOf(
                "word/document.xml" to
                    """<w:document xmlns:w="x"><w:body>""" +
                    """<w:p><w:r><w:t>First line</w:t></w:r></w:p>""" +
                    """<w:p><w:r><w:t>Second </w:t></w:r><w:r><w:t>line</w:t></w:r></w:p>""" +
                    """</w:body></w:document>""",
            ),
        )
        val result = OfficeText.extract(file, "docx")
        assertEquals("First line\nSecond line", result?.text)
    }

    @Test
    fun docxEntitiesAndTabsSurvive() {
        val file = zip(
            "b.docx",
            mapOf(
                "word/document.xml" to
                    """<w:document xmlns:w="x"><w:body><w:p><w:r><w:t>Fish &amp; chips</w:t></w:r><w:tab/><w:r><w:t>5€</w:t></w:r></w:p></w:body></w:document>""",
            ),
        )
        val text = OfficeText.extract(file, "docx")?.text
        assertTrue(text!!.contains("Fish & chips"))
        assertTrue(text.contains("5€"))
    }

    @Test
    fun pptxSlidesKeepSlideOrderAndSeparate() {
        val file = zip(
            "c.pptx",
            mapOf(
                "ppt/slides/slide2.xml" to
                    """<p:sld xmlns:p="x" xmlns:a="y"><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>Second slide</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>""",
                "ppt/slides/slide1.xml" to
                    """<p:sld xmlns:p="x" xmlns:a="y"><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>First slide</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>""",
            ),
        )
        val text = OfficeText.extract(file, "pptx")?.text ?: error("pptx extraction failed")
        assertTrue(text.indexOf("First slide") < text.indexOf("Second slide"))
    }

    @Test
    fun xlsxSharedStringsResolveToCellText() {
        val file = zip(
            "d.xlsx",
            mapOf(
                "xl/sharedStrings.xml" to
                    """<sst xmlns="x"><si><t>Name</t></si><si><t>Quarterly plan</t></si></sst>""",
                "xl/worksheets/sheet1.xml" to
                    """<worksheet xmlns="x"><sheetData>""" +
                    """<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>""" +
                    """<row r="2"><c r="A2" t="s"><v>1</v></c><c r="B2"><v>42</v></c></row>""" +
                    """</sheetData></worksheet>""",
            ),
        )
        val text = OfficeText.extract(file, "xlsx")?.text ?: error("xlsx extraction failed")
        val lines = text.lines()
        assertEquals("Name\tQuarterly plan", lines[0])
        assertEquals("Quarterly plan\t42", lines[1])
    }

    @Test
    fun xlsxInlineStringsAndEmptyCellsAreHandled() {
        val file = zip(
            "e.xlsx",
            mapOf(
                "xl/worksheets/sheet1.xml" to
                    """<worksheet xmlns="x"><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>inline</t></is></c><c r="B1"/><c r="C1"><v>7</v></c></row></sheetData></worksheet>""",
            ),
        )
        val text = OfficeText.extract(file, "xlsx")?.text
        assertEquals("inline\t\t7", text)
    }

    @Test
    fun malformedAndWrongFilesReturnNullNotCrash() {
        val garbage = tmp.newFile("f.docx")
        garbage.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        assertNull(OfficeText.extract(garbage, "docx"))

        // A valid zip missing the document part is not a readable docx.
        val noPart = zip("g.docx", mapOf("unrelated.xml" to "<x/>"))
        assertNull(OfficeText.extract(noPart, "docx"))

        val empty = tmp.newFile("h.docx")
        assertNull(OfficeText.extract(empty, "docx"))
    }

    @Test
    fun unsupportedExtensionsAreNotExtracted() {
        val file = zip("i.zip", mapOf("word/document.xml" to docxXml("hidden")))
        assertNull(OfficeText.extract(file, "doc"))
        assertNull(OfficeText.extract(file, "zip"))
    }

    @Test
    fun docxHeadingsCarryStructureMarks() {
        val file = zip(
            "h.docx",
            mapOf(
                "word/document.xml" to
                    """<w:document xmlns:w="x"><w:body>""" +
                    """<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Quarterly plan</w:t></w:r></w:p>""" +
                    """<w:p><w:r><w:t>Body text here.</w:t></w:r></w:p>""" +
                    """<w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>Open items</w:t></w:r></w:p>""" +
                    """</w:body></w:document>""",
            ),
        )
        val result = OfficeText.extract(file, "docx") ?: error("docx extraction failed")
        assertTrue(result.structure.contains("0:1"))
        assertTrue(result.structure.contains("2:2"))
        assertTrue(!result.structure.contains("1:"))
    }

    @Test
    fun pptxSlidesOpenWithSectionCaptions() {
        val file = zip(
            "cap.pptx",
            mapOf(
                "ppt/slides/slide1.xml" to
                    """<p:sld xmlns:p="x" xmlns:a="y"><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>First slide</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>""",
            ),
        )
        val text = OfficeText.extract(file, "pptx")?.text ?: error("pptx extraction failed")
        assertTrue(text.startsWith("\u0001Slide 1"))
    }
}
