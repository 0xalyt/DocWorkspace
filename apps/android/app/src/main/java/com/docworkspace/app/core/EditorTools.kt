package com.docworkspace.app.core

/**
 * Pure editing rules shared by the screen and its tests. Keeping find/replace,
 * Markdown insertion, JSON validation/formatting and undo grouping here means
 * the Compose layer only has to move a TextFieldValue around.
 */

data class TextEdit(val text: String, val selectionStart: Int, val selectionEnd: Int)

data class ReplaceResult(
    val text: String,
    val replacements: Int,
    val selectionStart: Int,
    val selectionEnd: Int,
)

data class JsonIssue(
    val message: String,
    /** Zero-based offset into the source. */
    val offset: Int,
    val line: Int,
    val column: Int,
) {
    val label: String get() = "Line $line, column $column · $message"
}

data class JsonFormatResult(val formatted: String?, val issue: JsonIssue?)

enum class JsonTokenKind { Key, String, Number, Keyword, Punctuation, Invalid }

data class JsonSpan(val start: Int, val end: Int, val kind: JsonTokenKind)

data class HistoryEntry(val text: String, val selectionStart: Int, val selectionEnd: Int)

/**
 * Coalesces a typing burst into one undo step. Selection-only changes are not
 * recorded; an undo restores both text and the selection it belonged to.
 */
class EditorHistory(
    private var limit: Int = 50,
    private val gapMs: Long = 700L,
) {
    private val undo = ArrayDeque<HistoryEntry>()
    private val redo = ArrayDeque<HistoryEntry>()
    private var lastRecordAt = 0L

    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()
    val undoDepth: Int get() = undo.size
    val redoDepth: Int get() = redo.size

    fun resize(newLimit: Int) {
        limit = newLimit.coerceAtLeast(1)
        while (undo.size > limit) undo.removeFirst()
        while (redo.size > limit) redo.removeFirst()
    }

    fun reset() {
        undo.clear()
        redo.clear()
        lastRecordAt = 0L
    }

    /** Call before applying a text change, with the state being left behind. */
    fun record(text: String, start: Int, end: Int, now: Long) {
        if (undo.isEmpty() || now - lastRecordAt > gapMs) {
            undo.addLast(HistoryEntry(text, start, end))
            while (undo.size > limit) undo.removeFirst()
            lastRecordAt = now
        }
        redo.clear()
    }

    fun undo(currentText: String, start: Int, end: Int): HistoryEntry? {
        val previous = undo.removeLastOrNull() ?: return null
        redo.addLast(HistoryEntry(currentText, start, end))
        while (redo.size > limit) redo.removeFirst()
        lastRecordAt = 0L
        return previous
    }

    fun redo(currentText: String, start: Int, end: Int): HistoryEntry? {
        val next = redo.removeLastOrNull() ?: return null
        undo.addLast(HistoryEntry(currentText, start, end))
        while (undo.size > limit) undo.removeFirst()
        lastRecordAt = 0L
        return next
    }
}

object EditorTools {

    /** The dominant newline sequence in an existing document. Ties favour CRLF
        because the PC is the source of truth and mixed files are usually the
        result of an editor inserting LF into a Windows document. */
    fun preferredLineEnding(text: String): String {
        var crlf = 0
        var lf = 0
        var i = 0
        while (i < text.length) {
            when {
                text[i] == '\r' && i + 1 < text.length && text[i + 1] == '\n' -> {
                    crlf += 1
                    i += 2
                }
                text[i] == '\n' -> {
                    lf += 1
                    i += 1
                }
                else -> i += 1
            }
        }
        return if (crlf > 0 && crlf >= lf) "\r\n" else "\n"
    }

    private fun normalizeNewlines(text: String, newline: String): String =
        text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace("\n", newline)

    /**
     * Converts only the newline sequences introduced by one edit. The unchanged
     * prefix and suffix keep their original bytes, so opening and saving a file
     * never rewrites lines the person did not touch. Selection offsets are
     * mapped through the inserted text rather than merely shifted at the end.
     */
    fun normalizeInsertedLineEndings(
        beforeText: String,
        afterText: String,
        selectionStart: Int,
        selectionEnd: Int,
        newline: String,
    ): TextEdit {
        if (newline == "\n" || beforeText == afterText) {
            return TextEdit(afterText, selectionStart, selectionEnd)
        }
        // Ordinary typing is the hot path. When one character appeared and the
        // caret sits directly after it, a non-newline character cannot affect
        // line endings, so do not diff the whole document for every keystroke.
        if (
            afterText.length == beforeText.length + 1 &&
            selectionStart == selectionEnd &&
            selectionEnd in 1..afterText.length
        ) {
            val inserted = afterText[selectionEnd - 1]
            if (inserted != '\n' && inserted != '\r') {
                return TextEdit(afterText, selectionStart, selectionEnd)
            }
        }

        var prefix = 0
        val prefixLimit = minOf(beforeText.length, afterText.length)
        while (prefix < prefixLimit && beforeText[prefix] == afterText[prefix]) prefix += 1

        var suffix = 0
        val suffixLimit = minOf(beforeText.length - prefix, afterText.length - prefix)
        while (
            suffix < suffixLimit &&
            beforeText[beforeText.length - 1 - suffix] == afterText[afterText.length - 1 - suffix]
        ) {
            suffix += 1
        }

        val insertedEnd = afterText.length - suffix
        if (insertedEnd < prefix) return TextEdit(afterText, selectionStart, selectionEnd)
        val inserted = afterText.substring(prefix, insertedEnd)
        val normalizedInserted = normalizeNewlines(inserted, newline)
        if (normalizedInserted == inserted) {
            return TextEdit(afterText, selectionStart, selectionEnd)
        }

        val normalizedText = afterText.substring(0, prefix) +
            normalizedInserted +
            afterText.substring(insertedEnd)
        val delta = normalizedInserted.length - inserted.length

        fun mapOffset(offset: Int): Int = when {
            offset <= prefix -> offset
            offset >= insertedEnd -> offset + delta
            else -> prefix + normalizeNewlines(inserted.substring(0, offset - prefix), newline).length
        }

        val start = mapOffset(selectionStart).coerceIn(0, normalizedText.length)
        val end = mapOffset(selectionEnd).coerceIn(start, normalizedText.length)
        return TextEdit(normalizedText, start, end)
    }

    fun findMatches(text: String, query: String, matchCase: Boolean = false): List<IntRange> {
        if (query.isEmpty()) return emptyList()
        val matches = ArrayList<IntRange>()
        var from = 0
        while (from <= text.length - query.length) {
            val at = text.indexOf(query, from, ignoreCase = !matchCase)
            if (at < 0) break
            matches += at until at + query.length
            from = at + query.length
        }
        return matches
    }

    fun replace(
        text: String,
        range: IntRange,
        replacement: String,
    ): TextEdit {
        val start = range.first.coerceIn(0, text.length)
        val end = (range.last + 1).coerceIn(start, text.length)
        val next = text.substring(0, start) + replacement + text.substring(end)
        val caret = start + replacement.length
        return TextEdit(next, caret, caret)
    }

    fun replaceAll(
        text: String,
        query: String,
        replacement: String,
        matchCase: Boolean = false,
    ): ReplaceResult {
        val matches = findMatches(text, query, matchCase)
        if (matches.isEmpty()) return ReplaceResult(text, 0, 0, 0)
        val out = StringBuilder(text.length + replacement.length * matches.size)
        var cursor = 0
        var lastEnd = 0
        for (match in matches) {
            out.append(text, cursor, match.first)
            out.append(replacement)
            cursor = match.last + 1
            lastEnd = out.length
        }
        out.append(text, cursor, text.length)
        return ReplaceResult(out.toString(), matches.size, lastEnd, lastEnd)
    }

    fun wordCount(text: String): Int =
        text.split(Regex("\\s+")).count { it.isNotEmpty() }


    fun noun(count: Int, singular: String, plural: String): String =
        if (count == 1) singular else plural

    /** User-perceived characters, not UTF-16 code units. */
    fun characterCount(text: String): Int =
        text.codePointCount(0, text.length)

    fun lineColumn(text: String, offset: Int): Pair<Int, Int> {
        val safe = offset.coerceIn(0, text.length)
        var line = 1
        var lineStart = 0
        var i = 0
        while (i < safe) {
            if (text[i] == '\n') {
                line++
                lineStart = i + 1
            }
            i++
        }
        return line to (safe - lineStart + 1)
    }

    fun lineStart(text: String, offset: Int): Int {
        val safe = offset.coerceIn(0, text.length)
        val newline = text.lastIndexOf('\n', (safe - 1).coerceAtLeast(0))
        return if (newline < 0) 0 else newline + 1
    }

    fun lineEnd(text: String, offset: Int): Int {
        val safe = offset.coerceIn(0, text.length)
        val newline = text.indexOf('\n', safe)
        return if (newline < 0) text.length else newline
    }

    /**
     * Wraps or unwraps the selection with a marker. With no selection the
     * marker pair is inserted and the caret lands between them.
     */
    fun toggleInline(text: String, start: Int, end: Int, marker: String): TextEdit {
        val (from, to) = normalize(text, start, end)
        if (from == to) {
            val next = text.substring(0, from) + marker + marker + text.substring(from)
            val caret = from + marker.length
            return TextEdit(next, caret, caret)
        }
        val selected = text.substring(from, to)
        if (selected.startsWith(marker) && selected.endsWith(marker) &&
            selected.length >= marker.length * 2
        ) {
            val inner = selected.substring(marker.length, selected.length - marker.length)
            val next = text.substring(0, from) + inner + text.substring(to)
            return TextEdit(next, from, from + inner.length)
        }
        // The natural flow for a toolbar is: select text, press Bold, then press
        // Bold again. The second press has the inner text selected, with the
        // markers sitting just outside it, so unwrap from there too.
        if (from >= marker.length && to + marker.length <= text.length &&
            text.substring(from - marker.length, from) == marker &&
            text.substring(to, to + marker.length) == marker
        ) {
            val inner = text.substring(from, to)
            val next = text.substring(0, from - marker.length) + inner + text.substring(to + marker.length)
            return TextEdit(next, from - marker.length, to - marker.length)
        }
        val next = text.substring(0, from) + marker + selected + marker + text.substring(to)
        return TextEdit(next, from + marker.length, to + marker.length)
    }

    /** Adds or removes a prefix on every non-empty selected line. */
    fun toggleLinePrefix(text: String, start: Int, end: Int, prefix: String): TextEdit {
        val (from, to) = normalize(text, start, end)
        val blockStart = lineStart(text, from)
        val blockEnd = lineEnd(text, to)
        val block = text.substring(blockStart, blockEnd)
        val lines = block.split('\n')
        val nonEmpty = lines.filter { it.isNotBlank() }
        val allPrefixed = nonEmpty.isNotEmpty() && nonEmpty.all { it.startsWith(prefix) }
        val changed = lines.joinToString("\n") { line ->
            when {
                line.isBlank() -> line
                allPrefixed -> line.removePrefix(prefix)
                else -> prefix + line
            }
        }
        val next = text.substring(0, blockStart) + changed + text.substring(blockEnd)
        val newFrom = blockStart + changed.indexOfFirst { it != '\n' }.coerceAtLeast(0)
        val newEnd = blockStart + changed.length
        return TextEdit(next, newFrom, newEnd)
    }

    fun toggleHeading(text: String, start: Int, end: Int, level: Int = 1): TextEdit {
        val safeLevel = level.coerceIn(1, 6)
        val (from, to) = normalize(text, start, end)
        val blockStart = lineStart(text, from)
        val blockEnd = lineEnd(text, to)
        val block = text.substring(blockStart, blockEnd)
        val heading = Regex("^#{1,6}\\s+")
        val lines = block.split('\n')
        val already = lines.filter { it.isNotBlank() }.all { heading.containsMatchIn(it) }
        val changed = lines.joinToString("\n") { line ->
            when {
                line.isBlank() -> line
                already -> line.replaceFirst(heading, "")
                else -> "#".repeat(safeLevel) + " " + line.replaceFirst(heading, "")
            }
        }
        val next = text.substring(0, blockStart) + changed + text.substring(blockEnd)
        return TextEdit(next, blockStart + changed.length, blockStart + changed.length)
    }

    fun insertLink(text: String, start: Int, end: Int, url: String = "https://"): TextEdit {
        val (from, to) = normalize(text, start, end)
        val label = text.substring(from, to).ifBlank { "link text" }
        val snippet = "[$label]($url)"
        val next = text.substring(0, from) + snippet + text.substring(to)
        if (from == to) {
            val labelStart = from + 1
            return TextEdit(next, labelStart, labelStart + label.length)
        }
        val urlStart = from + label.length + 3
        return TextEdit(next, urlStart, urlStart + url.length)
    }

    fun insertCodeBlock(text: String, start: Int, end: Int): TextEdit {
        val (from, to) = normalize(text, start, end)
        val body = text.substring(from, to)
        val needsLeading = from > 0 && text[from - 1] != '\n'
        val prefix = if (needsLeading) "\n```\n" else "```\n"
        val suffix = if (body.endsWith("\n") || body.isEmpty()) "```\n" else "\n```\n"
        val next = text.substring(0, from) + prefix + body + suffix + text.substring(to)
        val bodyStart = from + prefix.length
        return TextEdit(next, bodyStart, bodyStart + body.length)
    }

    fun validateJson(text: String): JsonIssue? = parseJson(text)?.second

    fun formatJson(text: String): JsonFormatResult {
        val (value, issue) = parseJson(text)
        if (value == null) return JsonFormatResult(null, issue ?: JsonIssue("Not valid JSON", 0, 1, 1))
        if (text.isBlank()) return JsonFormatResult(null, JsonIssue("There is nothing to format", 0, 1, 1))
        val trailingNewline = text.endsWith("\n") || text.endsWith('\r')
        return JsonFormatResult(renderJson(value) + if (trailingNewline) "\n" else "", null)
    }

    /**
     * Token ranges for a highlighter. It is intentionally tolerant: an
     * unterminated string is highlighted to the end instead of throwing, so
     * half-typed JSON still renders while the cursor is inside it.
     */
    fun jsonSpans(text: String): List<JsonSpan> {
        val spans = ArrayList<JsonSpan>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    val start = i
                    i++
                    var closed = false
                    while (i < text.length) {
                        if (text[i] == '\\') {
                            i = (i + 2).coerceAtMost(text.length)
                            continue
                        }
                        if (text[i] == '"') {
                            i++
                            closed = true
                            break
                        }
                        i++
                    }
                    var j = i
                    while (j < text.length && text[j].isWhitespace()) j++
                    val isKey = closed && j < text.length && text[j] == ':'
                    spans += JsonSpan(start, i, if (isKey) JsonTokenKind.Key else JsonTokenKind.String)
                }

                c == '-' || c.isDigit() -> {
                    val start = i
                    i++
                    while (i < text.length && (text[i].isDigit() || text[i] in ".eE+-")) i++
                    spans += JsonSpan(start, i, JsonTokenKind.Number)
                }

                c.isLetter() -> {
                    val start = i
                    while (i < text.length && text[i].isLetter()) i++
                    val word = text.substring(start, i)
                    val kind = if (word in setOf("true", "false", "null")) {
                        JsonTokenKind.Keyword
                    } else {
                        JsonTokenKind.Invalid
                    }
                    spans += JsonSpan(start, i, kind)
                }

                c.isWhitespace() -> i++

                c in "{}[],:" -> {
                    spans += JsonSpan(i, i + 1, JsonTokenKind.Punctuation)
                    i++
                }

                else -> {
                    spans += JsonSpan(i, i + 1, JsonTokenKind.Invalid)
                    i++
                }
            }
        }
        return spans
    }

    private fun normalize(text: String, start: Int, end: Int): Pair<Int, Int> {
        val a = start.coerceIn(0, text.length)
        val b = end.coerceIn(0, text.length)
        return if (a <= b) a to b else b to a
    }

    // ---- JSON parser -------------------------------------------------------

    private sealed interface JsonValue {
        data class ObjectValue(val members: List<Pair<String, JsonValue>>) : JsonValue
        data class ArrayValue(val items: List<JsonValue>) : JsonValue
        data class StringValue(val raw: String) : JsonValue
        data class NumberValue(val raw: String) : JsonValue
        data class LiteralValue(val raw: String) : JsonValue
    }

    private class JsonFailure(val issue: JsonIssue) : Exception(issue.message)

    private class Parser(private val source: String) {
        private var i = 0

        fun parse(): JsonValue {
            skipWhitespace()
            if (i >= source.length) fail("Document is empty; expected a value")
            val value = readValue()
            skipWhitespace()
            if (i < source.length) {
                fail("Unexpected character '${source[i]}' after the value")
            }
            return value
        }

        private fun readValue(): JsonValue {
            skipWhitespace()
            if (i >= source.length) fail("Expected a value")
            return when (val c = source[i]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> JsonValue.StringValue(readString())
                't' -> readLiteral("true")
                'f' -> readLiteral("false")
                'n' -> readLiteral("null")
                '-', in '0'..'9' -> readNumber()
                else -> fail("Unexpected character '$c'; expected a value")
            }
        }

        private fun readObject(): JsonValue {
            val start = i
            i++ // {
            val members = mutableListOf<Pair<String, JsonValue>>()
            skipWhitespace()
            if (peek('}')) {
                i++
                return JsonValue.ObjectValue(members)
            }
            while (true) {
                skipWhitespace()
                if (peek('}')) {
                    fail("Trailing comma before '}'")
                }
                if (!peek('"')) fail("Expected a quoted property name")
                val keyRaw = readString()
                skipWhitespace()
                if (!peek(':')) fail("Expected ':' after the property name")
                i++
                val value = readValue()
                members += keyRaw to value
                skipWhitespace()
                when {
                    peek(',') -> {
                        i++
                        skipWhitespace()
                        if (peek('}')) fail("Trailing comma before '}'")
                    }
                    peek('}') -> {
                        i++
                        return JsonValue.ObjectValue(members)
                    }
                    i >= source.length -> fail("Unterminated object; expected '}'", start)
                    else -> fail("Expected ',' or '}' after the property value")
                }
            }
        }

        private fun readArray(): JsonValue {
            val start = i
            i++ // [
            val items = mutableListOf<JsonValue>()
            skipWhitespace()
            if (peek(']')) {
                i++
                return JsonValue.ArrayValue(items)
            }
            while (true) {
                skipWhitespace()
                if (peek(']')) fail("Trailing comma before ']'")
                items += readValue()
                skipWhitespace()
                when {
                    peek(',') -> {
                        i++
                        skipWhitespace()
                        if (peek(']')) fail("Trailing comma before ']'")
                    }
                    peek(']') -> {
                        i++
                        return JsonValue.ArrayValue(items)
                    }
                    i >= source.length -> fail("Unterminated array; expected ']'", start)
                    else -> fail("Expected ',' or ']' after the array item")
                }
            }
        }

        private fun readString(): String {
            val start = i
            i++ // opening quote
            val out = StringBuilder()
            out.append('"')
            while (i < source.length) {
                val c = source[i]
                when {
                    c == '"' -> {
                        out.append('"')
                        i++
                        return out.toString()
                    }
                    c == '\\' -> {
                        if (i + 1 >= source.length) {
                            fail("Unterminated escape sequence", i)
                        }
                        val escape = source[i + 1]
                        if (escape !in "\"\\/bfnrtu") {
                            fail("Invalid escape '\\$escape'", i)
                        }
                        if (escape == 'u') {
                            if (i + 5 >= source.length) fail("Incomplete unicode escape", i)
                            val hex = source.substring(i + 2, i + 6)
                            if (!hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                                fail("Invalid unicode escape '\\u$hex'", i)
                            }
                            out.append(source, i, i + 6)
                            i += 6
                        } else {
                            out.append(source, i, i + 2)
                            i += 2
                        }
                    }
                    c.code < 0x20 -> fail("Control character in string", i)
                    else -> {
                        out.append(c)
                        i++
                    }
                }
            }
            fail("Unterminated string; expected a closing quote", start)
        }

        private fun readNumber(): JsonValue {
            val start = i
            if (peek('-')) i++
            if (i >= source.length) fail("Expected a digit", start)
            if (source[i] == '0') {
                i++
                if (i < source.length && source[i].isDigit()) {
                    fail("Numbers cannot start with a leading zero", start)
                }
            } else if (source[i] in '1'..'9') {
                while (i < source.length && source[i].isDigit()) i++
            } else {
                fail("Expected a digit", i)
            }
            if (i < source.length && source[i] == '.') {
                i++
                if (i >= source.length || !source[i].isDigit()) fail("Expected a digit after '.'", i)
                while (i < source.length && source[i].isDigit()) i++
            }
            if (i < source.length && (source[i] == 'e' || source[i] == 'E')) {
                i++
                if (i < source.length && (source[i] == '+' || source[i] == '-')) i++
                if (i >= source.length || !source[i].isDigit()) fail("Expected an exponent digit", i)
                while (i < source.length && source[i].isDigit()) i++
            }
            if (i < source.length && source[i] !in " \t\r\n,]}") {
                fail("Unexpected character '${source[i]}' in number", i)
            }
            return JsonValue.NumberValue(source.substring(start, i))
        }

        private fun readLiteral(word: String): JsonValue {
            if (!source.startsWith(word, i)) {
                fail("Expected '$word'", i)
            }
            i += word.length
            if (i < source.length && source[i] !in " \t\r\n,]}") {
                fail("Unexpected character '${source[i]}' after '$word'", i)
            }
            return JsonValue.LiteralValue(word)
        }

        private fun skipWhitespace() {
            while (i < source.length && source[i] in " \t\r\n") i++
        }

        private fun peek(c: Char): Boolean = i < source.length && source[i] == c

        private fun fail(message: String, at: Int = i): Nothing {
            val offset = at.coerceIn(0, source.length)
            val (line, column) = lineColumn(source, offset)
            throw JsonFailure(JsonIssue(message, offset, line, column))
        }
    }

    private fun parseJson(text: String): Pair<JsonValue?, JsonIssue?> {
        if (text.isBlank()) {
            return null to JsonIssue("Document is empty; expected a value", 0, 1, 1)
        }
        return try {
            Parser(text).parse() to null
        } catch (failure: JsonFailure) {
            null to failure.issue
        }
    }

    private fun renderJson(value: JsonValue, indent: Int = 0): String {
        val pad = "  ".repeat(indent)
        val childPad = "  ".repeat(indent + 1)
        return when (value) {
            is JsonValue.ObjectValue -> {
                if (value.members.isEmpty()) "{}"
                else value.members.joinToString(
                    separator = ",\n",
                    prefix = "{\n",
                    postfix = "\n$pad}",
                ) { (key, child) -> "$childPad$key: ${renderJson(child, indent + 1)}" }
            }

            is JsonValue.ArrayValue -> {
                if (value.items.isEmpty()) "[]"
                else value.items.joinToString(
                    separator = ",\n",
                    prefix = "[\n",
                    postfix = "\n$pad]",
                ) { child -> "$childPad${renderJson(child, indent + 1)}" }
            }

            is JsonValue.StringValue -> value.raw
            is JsonValue.NumberValue -> value.raw
            is JsonValue.LiteralValue -> value.raw
        }
    }
}
