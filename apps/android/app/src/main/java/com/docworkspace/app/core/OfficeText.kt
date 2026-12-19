package com.docworkspace.app.core

import java.io.File
import java.util.zip.ZipFile
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Read-only text extraction for OOXML office files (docx/xlsx/pptx) held as
 * verified local bytes. This is what makes a pinned copy genuinely useful
 * offline: the phone can read the document on a plane without asking the PC.
 *
 * The output is presentation text only — layout, images and formatting do not
 * survive. The verified original remains the authoritative bytes. Parsing is
 * defensive: a malformed or hostile archive yields `null`, never a crash or
 * an unbounded allocation.
 */
object OfficeText {
    /** Beyond this the preview would be unreadable on a phone anyway. */
    const val MAX_TEXT_CHARS = 512 * 1024
    /** OOXML parts are XML; a part larger than this is not a real document part. */
    private const val MAX_PART_BYTES = 64L * 1024 * 1024
    /** Zip bomb guard: refuse archives claiming extreme compression. */
    private const val MAX_TOTAL_UNCOMPRESSED = 256L * 1024 * 1024

    data class Extraction(val text: String, val truncated: Boolean, val structure: String = "")

    /** Same contract as the host extractor: `line:level` pairs for headings. */
    private fun encodeMarks(marks: List<Pair<Int, Int>>): String =
        marks.joinToString(",") { (line, level) -> "$line:$level" }

    private fun headingLevel(value: String): Int? {
        val lower = value.lowercase().replace(" ", "")
        if (lower == "title") return 1
        val rest = lower.removePrefix("heading")
        val level = rest.toIntOrNull() ?: return null
        return if (level in 1..6) minOf(level, 3) else null
    }

    /** Extracts presentation text, or null when the file cannot be read as
     * the format its extension claims. */
    fun extract(file: File, extension: String): Extraction? {
        if (!file.isFile || file.length() <= 0) return null
        if (extension.lowercase() == "rtf") {
            return RtfText.extract(file, MAX_TEXT_CHARS)?.let { (text, truncated) ->
                Extraction(text, truncated)
            }
        }
        return runCatching {
            ZipFile(file).use { zip ->
                if (!plausibleArchive(zip)) return null
                when (extension.lowercase()) {
                    "docx" -> extractDocx(zip)
                    "pptx" -> extractPptx(zip)
                    "xlsx" -> extractXlsx(zip)
                    else -> null
                }
            }
        }.getOrNull()
    }

    private fun plausibleArchive(zip: ZipFile): Boolean {
        var total = 0L
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val size = entries.nextElement().size
            if (size > 0) {
                total += size
                if (total > MAX_TOTAL_UNCOMPRESSED) return false
            }
        }
        return true
    }

    private fun newParser(): XmlPullParser =
        XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }.newPullParser()

    private class Writer {
        val out = StringBuilder()
        var truncated = false
        fun append(value: String) {
            if (truncated) return
            if (out.length + value.length > MAX_TEXT_CHARS) {
                val room = MAX_TEXT_CHARS - out.length
                if (room > 0) out.append(value.substring(0, room))
                truncated = true
            } else {
                out.append(value)
            }
        }
        fun newline() = append("\n")
    }

    private fun readPart(zip: ZipFile, name: String, parse: (XmlPullParser) -> Unit): Boolean {
        val entry = zip.getEntry(name) ?: return false
        if (entry.size > MAX_PART_BYTES) return false
        return runCatching {
            zip.getInputStream(entry).use { input ->
                val parser = newParser()
                parser.setInput(input, "UTF-8")
                parse(parser)
            }
        }.isSuccess
    }

    // ---- Word: word/document.xml — text in <w:t>, paragraphs split lines ----

    private fun extractDocx(zip: ZipFile): Extraction? {
        val writer = Writer()
        val marks = mutableListOf<Pair<Int, Int>>()
        var lineIndex = 0
        var paragraphLevel: Int? = null
        val found = readPart(zip, "word/document.xml") { parser ->
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name.substringAfterLast(':')) {
                        "t" -> {
                            if (parser.next() == XmlPullParser.TEXT) writer.append(parser.text)
                        }
                        "tab" -> writer.append(" ")
                        "br", "cr" -> {
                            writer.newline()
                            lineIndex++
                        }
                        "pStyle" -> {
                            // The attribute is namespaced (`w:val`); match by
                            // local name exactly as the host extractor does.
                            var value: String? = null
                            for (i in 0 until parser.attributeCount) {
                                if (parser.getAttributeName(i).substringAfterLast(':') == "val") {
                                    value = parser.getAttributeValue(i)
                                }
                            }
                            if (value != null) paragraphLevel = headingLevel(value)
                        }
                        "p" -> {
                            // Paragraph boundary; <w:t> inside still emits text after this.
                        }
                    }
                } else if (event == XmlPullParser.END_TAG &&
                    parser.name.substringAfterLast(':') == "p"
                ) {
                    paragraphLevel?.let { marks += lineIndex to it }
                    paragraphLevel = null
                    writer.newline()
                    lineIndex++
                }
                event = parser.next()
            }
        }
        if (!found) return null
        return Extraction(
            writer.out.toString().trimTrailingBlankLines(),
            writer.truncated,
            encodeMarks(marks),
        )
    }

    // ---- PowerPoint: ppt/slides/slideN.xml — text in <a:t>, slide order ----

    private fun extractPptx(zip: ZipFile): Extraction? {
        val slideNames = zip.entries().asSequence()
            .map { it.name }
            .filter { it.matches(Regex("ppt/slides/slide[0-9]+\\.xml")) }
            .sortedBy { it.removePrefix("ppt/slides/slide").removeSuffix(".xml").toIntOrNull() ?: 0 }
            .toList()
        if (slideNames.isEmpty()) return null
        val writer = Writer()
        var anyText = false
        for ((index, name) in slideNames.withIndex()) {
            if (writer.truncated) break
            if (index > 0) writer.newline()
            // Same caption contract as the host: the section marker readers
            // already know from workbooks, so a pinned deck reads slide by
            // slide offline exactly as it does online.
            writer.append("\u0001Slide ${index + 1}")
            writer.newline()
            var slideHasText = false
            readPart(zip, name) { parser ->
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG &&
                        parser.name.substringAfterLast(':') == "t"
                    ) {
                        if (parser.next() == XmlPullParser.TEXT) {
                            writer.append(parser.text)
                            slideHasText = true
                            anyText = true
                        }
                    } else if (event == XmlPullParser.END_TAG &&
                        parser.name.substringAfterLast(':') == "p"
                    ) {
                        writer.newline()
                    }
                    event = parser.next()
                }
            }
            if (slideHasText) writer.newline()
        }
        if (!anyText && slideNames.isEmpty()) return null
        return Extraction(writer.out.toString().trimTrailingBlankLines(), writer.truncated)
    }

    // ---- Excel: shared strings + sheet cells, one row per line ----

    private fun extractXlsx(zip: ZipFile): Extraction? {
        val shared = mutableListOf<String>()
        readPart(zip, "xl/sharedStrings.xml") { parser ->
            val current = StringBuilder()
            var inSi = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                val local = parser.name?.substringAfterLast(':') ?: ""
                when {
                    event == XmlPullParser.START_TAG && local == "si" -> {
                        inSi = true
                        current.clear()
                    }
                    event == XmlPullParser.START_TAG && local == "t" && inSi -> {
                        if (parser.next() == XmlPullParser.TEXT) current.append(parser.text)
                    }
                    event == XmlPullParser.END_TAG && local == "si" -> {
                        shared.add(current.toString())
                        inSi = false
                    }
                }
                event = parser.next()
            }
        }

        val sheetNames = zip.entries().asSequence()
            .map { it.name }
            .filter { it.matches(Regex("xl/worksheets/sheet[0-9]+\\.xml")) }
            .sortedBy { it.removePrefix("xl/worksheets/sheet").removeSuffix(".xml").toIntOrNull() ?: 0 }
            .toList()
        if (sheetNames.isEmpty()) return null

        val writer = Writer()
        var sawRow = false
        for ((index, name) in sheetNames.withIndex()) {
            if (writer.truncated) break
            if (index > 0) writer.newline()
            readPart(zip, name) { parser ->
                var event = parser.eventType
                var cellType = ""
                var cellValue = StringBuilder()
                var inCell = false
                var inInlineText = false
                while (event != XmlPullParser.END_DOCUMENT) {
                    val local = parser.name?.substringAfterLast(':') ?: ""
                    when {
                        event == XmlPullParser.START_TAG && local == "c" -> {
                            inCell = true
                            cellType = run {
                                var value = ""
                                for (i in 0 until parser.attributeCount) {
                                    if (parser.getAttributeName(i) == "t") value = parser.getAttributeValue(i)
                                }
                                value
                            }
                            cellValue = StringBuilder()
                            inInlineText = false
                        }
                        event == XmlPullParser.START_TAG && local == "is" && inCell -> inInlineText = true
                        event == XmlPullParser.START_TAG && local == "v" && inCell -> {
                            if (parser.next() == XmlPullParser.TEXT) cellValue.append(parser.text)
                        }
                        event == XmlPullParser.START_TAG && local == "t" && inInlineText -> {
                            if (parser.next() == XmlPullParser.TEXT) cellValue.append(parser.text)
                        }
                        event == XmlPullParser.END_TAG && local == "c" && inCell -> {
                            val raw = cellValue.toString()
                            val resolved = when {
                                cellType == "s" -> raw.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                                else -> raw
                            }
                            if (resolved.isNotEmpty()) writer.append(resolved)
                            writer.append("\t")
                            inCell = false
                        }
                        event == XmlPullParser.END_TAG && local == "row" -> {
                            writer.newline()
                            sawRow = true
                        }
                    }
                    event = parser.next()
                }
            }
        }
        if (!sawRow) return null
        return Extraction(
            writer.out.toString().lines().joinToString("\n") { it.trimEnd('\t') }.trimTrailingBlankLines(),
            writer.truncated,
        )
    }

    private fun String.trimTrailingBlankLines(): String = trimEnd('\n', ' ', '\t')
}
