package com.docworkspace.app

import com.docworkspace.app.core.EditorHistory
import com.docworkspace.app.core.EditorTools
import com.docworkspace.app.core.JsonTokenKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorToolsTest {

    @Test
    fun preferredLineEndingFollowsTheDocumentMajority() {
        assertEquals("\r\n", EditorTools.preferredLineEnding("one\r\ntwo\r\n"))
        assertEquals("\r\n", EditorTools.preferredLineEnding("one\r\ntwo\nthree\r\n"))
        assertEquals("\n", EditorTools.preferredLineEnding("one\ntwo\n"))
        assertEquals("\n", EditorTools.preferredLineEnding("plain"))
    }

    @Test
    fun typedNewlineInCrlfDocumentBecomesCrlfAndMovesCaretPastBothBytes() {
        val before = "one\r\ntwo"
        val after = before + "\n"
        val edit = EditorTools.normalizeInsertedLineEndings(
            beforeText = before,
            afterText = after,
            selectionStart = after.length,
            selectionEnd = after.length,
            newline = "\r\n",
        )
        assertEquals("one\r\ntwo\r\n", edit.text)
        assertEquals(edit.text.length, edit.selectionStart)
        assertEquals(edit.selectionStart, edit.selectionEnd)
    }

    @Test
    fun pastedLfBlockIsConvertedWithoutRewritingUnchangedCrlfBytes() {
        val before = "a\r\nz"
        val at = 3
        val pasted = "one\ntwo\n"
        val after = before.substring(0, at) + pasted + before.substring(at)
        val caret = at + pasted.length
        val edit = EditorTools.normalizeInsertedLineEndings(
            beforeText = before,
            afterText = after,
            selectionStart = caret,
            selectionEnd = caret,
            newline = "\r\n",
        )
        assertEquals("a\r\none\r\ntwo\r\nz", edit.text)
        assertEquals("a\r\none\r\ntwo\r\n".length, edit.selectionStart)
        assertEquals('z', edit.text[edit.selectionStart])
    }

    @Test
    fun newlineSelectionInsideAPasteMapsThroughTheLongerCrlfBytes() {
        val before = "a\r\nz"
        val at = 3
        val pasted = "ab\ncd"
        val after = before.substring(0, at) + pasted + before.substring(at)
        val caretAfterNewline = at + 3
        val edit = EditorTools.normalizeInsertedLineEndings(
            beforeText = before,
            afterText = after,
            selectionStart = caretAfterNewline,
            selectionEnd = caretAfterNewline,
            newline = "\r\n",
        )
        assertEquals("a\r\nab\r\ncdz", edit.text)
        assertEquals(at + 4, edit.selectionStart)
    }

    @Test
    fun lfDocumentsAndDeletionsAreNotRewritten() {
        val lf = "one\ntwo\n"
        val typed = EditorTools.normalizeInsertedLineEndings(
            beforeText = "one\ntwo",
            afterText = lf,
            selectionStart = lf.length,
            selectionEnd = lf.length,
            newline = "\n",
        )
        assertEquals(lf, typed.text)

        val before = "a\r\nb"
        val deleted = "a\r\n"
        val removal = EditorTools.normalizeInsertedLineEndings(
            beforeText = before,
            afterText = deleted,
            selectionStart = deleted.length,
            selectionEnd = deleted.length,
            newline = "\r\n",
        )
        assertEquals(deleted, removal.text)
    }

    @Test
    fun wholeDocumentFormattingUsesThePreferredEnding() {
        val before = "a\r\nb"
        val formatted = "a\nb\n"
        val edit = EditorTools.normalizeInsertedLineEndings(
            beforeText = before,
            afterText = formatted,
            selectionStart = formatted.length,
            selectionEnd = formatted.length,
            newline = "\r\n",
        )
        assertEquals("a\r\nb\r\n", edit.text)
        assertEquals(edit.text.length, edit.selectionStart)
    }

    @Test
    fun findIsCaseSensitiveOnlyWhenAsked() {
        val text = "One one ONE one"
        assertEquals(4, EditorTools.findMatches(text, "one").size)
        assertEquals(2, EditorTools.findMatches(text, "one", matchCase = true).size)
        assertEquals(0, EditorTools.findMatches(text, "").size)
    }

    @Test
    fun findHandlesMultilingualAndUnicode() {
        val text = "Ünïcode документ — Ünïcode"
        assertEquals(2, EditorTools.findMatches(text, "Ünïcode").size)
        assertEquals(1, EditorTools.findMatches(text, "документ").size)
    }

    @Test
    fun replaceAllDoesNotReScanInsertedText() {
        val result = EditorTools.replaceAll("a a a", "a", "aa")
        assertEquals("aa aa aa", result.text)
        assertEquals(3, result.replacements)
        assertEquals(8, result.selectionStart)
    }

    @Test
    fun replaceOneKeepsTheCaretAfterTheReplacement() {
        val text = "hello world"
        val range = EditorTools.findMatches(text, "world").single()
        val edit = EditorTools.replace(text, range, "там")
        assertEquals("hello там", edit.text)
        assertEquals(edit.text.length, edit.selectionStart)
        assertEquals(edit.selectionStart, edit.selectionEnd)
    }

    @Test
    fun wordAndCharacterCountsUseUserPerceivedCharacters() {
        assertEquals(3, EditorTools.wordCount("  one\ntwo\tthree  "))
        assertEquals(0, EditorTools.wordCount("   \n "))
        assertEquals(2, EditorTools.characterCount("a😀"))
        assertEquals(3, EditorTools.characterCount("a😀b"))
    }

    @Test
    fun inlineMarkersWrapAndUnwrap() {
        val wrapped = EditorTools.toggleInline("say hello now", 4, 9, "**")
        assertEquals("say **hello** now", wrapped.text)
        assertEquals(6, wrapped.selectionStart)

        val unwrapped = EditorTools.toggleInline(wrapped.text, 6, 11, "**")
        assertEquals("say hello now", unwrapped.text)
        assertEquals(4, unwrapped.selectionStart)
        assertEquals(9, unwrapped.selectionEnd)
    }

    @Test
    fun emptyInlineSelectionPlacesCaretBetweenMarkers() {
        val edit = EditorTools.toggleInline("abc", 1, 1, "`")
        assertEquals("a``bc", edit.text)
        assertEquals(2, edit.selectionStart)
        assertEquals(2, edit.selectionEnd)
    }

    @Test
    fun linePrefixTogglesEverySelectedNonEmptyLine() {
        val added = EditorTools.toggleLinePrefix("one\n\ntwo", 0, 8, "- ")
        assertEquals("- one\n\n- two", added.text)

        val removed = EditorTools.toggleLinePrefix(added.text, 0, added.text.length, "- ")
        assertEquals("one\n\ntwo", removed.text)
    }

    @Test
    fun headingTogglesWithoutDuplicatingHashes() {
        val added = EditorTools.toggleHeading("Title\nBody", 0, 0, 2)
        assertEquals("## Title\nBody", added.text)
        // A second application removes the heading from the current line.
        val removed = EditorTools.toggleHeading(added.text, 3, 3, 1)
        assertEquals("Title\nBody", removed.text)
    }

    @Test
    fun linkAndCodeBlockInsertUsableSkeletons() {
        val link = EditorTools.insertLink("read this", 5, 9)
        assertEquals("read [this](https://)", link.text)
        assertEquals(12, link.selectionStart)
        assertEquals(20, link.selectionEnd)

        val emptyLink = EditorTools.insertLink("", 0, 0)
        assertEquals("[link text](https://)", emptyLink.text)
        assertEquals(1, emptyLink.selectionStart)
        assertEquals(10, emptyLink.selectionEnd)

        val code = EditorTools.insertCodeBlock("line", 0, 4)
        assertEquals("```\nline\n```\n", code.text)
        assertEquals(4, code.selectionStart)
        assertEquals(8, code.selectionEnd)
    }

    @Test
    fun jsonFormattingIsStableAndPreservesEscapes() {
        val result = EditorTools.formatJson("""{"a":1,"b":[true,null],"c":"x\ny"}""")
        assertNull(result.issue)
        assertEquals(
            "{\n  \"a\": 1,\n  \"b\": [\n    true,\n    null\n  ],\n  \"c\": \"x\\ny\"\n}",
            result.formatted,
        )
    }

    @Test
    fun jsonFormattingKeepsWhetherTheSourceEndedInANewline() {
        assertEquals("{\n  \"a\": 1\n}\n", EditorTools.formatJson("{\"a\":1}\n").formatted)
        assertEquals("{\n  \"a\": 1\n}", EditorTools.formatJson("{\"a\":1}").formatted)
    }

    @Test
    fun emptyJsonContainersStayCompact() {
        assertEquals("{}", EditorTools.formatJson("{}").formatted)
        assertEquals("[]", EditorTools.formatJson("[]").formatted)
        assertEquals("{\n  \"a\": {}\n}", EditorTools.formatJson("""{"a":{}}""").formatted)
    }

    @Test
    fun invalidJsonReportsLineAndColumnWithoutThrowing() {
        val trailing = EditorTools.validateJson("{\n  \"a\": 1,\n}")
        assertNotNull(trailing)
        assertEquals(3, trailing!!.line)
        assertTrue(trailing.message.contains("Trailing comma"))

        val unterminated = EditorTools.validateJson("{\n  \"a\": \"x\n}")
        assertNotNull(unterminated)
        assertEquals(2, unterminated!!.line)
        assertTrue(unterminated.message.contains("string", ignoreCase = true))
    }

    @Test
    fun invalidJsonIsReportedButNeverReturnedAsFormattedText() {
        val result = EditorTools.formatJson("""{"a":}""")
        assertNull(result.formatted)
        assertNotNull(result.issue)
        assertTrue(result.issue!!.label.contains("line 1", ignoreCase = true))

        listOf("", " ", "{\"a\": 01}", "[1,]", "{\"a\":1} extra", "tru", "[1 2]").forEach {
            val issue = EditorTools.validateJson(it)
            assertNotNull("expected an issue for <$it>", issue)
        }
    }

    @Test
    fun validJsonAcceptsNestedStructuresAndUnicodeEscapes() {
        val source = """{"ключ":["Ünïcode","\u00e9",{"n":-12.5e+3}],"ok":false}"""
        assertNull(EditorTools.validateJson(source))
        assertNotNull(EditorTools.formatJson(source).formatted)
    }

    @Test
    fun highlighterDistinguishesKeysStringsNumbersAndLiterals() {
        val spans = EditorTools.jsonSpans("""{"key": "value", "n": 12, "ok": true}""")
        assertEquals(3, spans.count { it.kind == JsonTokenKind.Key })
        assertEquals(1, spans.count { it.kind == JsonTokenKind.String })
        assertEquals(1, spans.count { it.kind == JsonTokenKind.Number })
        assertEquals(1, spans.count { it.kind == JsonTokenKind.Keyword })
    }

    @Test
    fun highlighterToleratesHalfTypedJson() {
        val spans = EditorTools.jsonSpans("{\"key\": \"unterminated")
        assertTrue(spans.any { it.kind == JsonTokenKind.Key })
        assertTrue(spans.any { it.kind == JsonTokenKind.String })
        // No exception and no zero-length spans that could confuse the layout.
        assertTrue(spans.all { it.end > it.start })
    }

    @Test
    fun historyGroupsRapidTypingAndRestoresSelection() {
        val history = EditorHistory(limit = 10, gapMs = 700)
        history.record("a", 1, 1, now = 0)
        history.record("ab", 2, 2, now = 100) // same burst, not a new checkpoint
        assertEquals(1, history.undoDepth)

        val undo = history.undo("abc", 3, 3)!!
        assertEquals("a", undo.text)
        assertEquals(1, undo.selectionStart)

        val redo = history.redo("a", 1, 1)!!
        assertEquals("abc", redo.text)
        assertEquals(3, redo.selectionStart)
    }

    @Test
    fun historyKeepsSlowEditsAsSeparateStepsAndHonoursLimit() {
        val history = EditorHistory(limit = 2, gapMs = 100)
        history.record("a", 1, 1, now = 0)
        history.record("ab", 2, 2, now = 500)
        history.record("abc", 3, 3, now = 1000)
        assertEquals(2, history.undoDepth)
        assertEquals("abc", history.undo("abcd", 4, 4)!!.text)
        assertEquals("ab", history.undo("abc", 3, 3)!!.text)
        assertNull(history.undo("ab", 2, 2))
    }
    @Test
    fun editorCountNounsUseSingularOnlyForOne() {
        assertEquals("word", EditorTools.noun(1, "word", "words"))
        assertEquals("words", EditorTools.noun(0, "word", "words"))
        assertEquals("chars", EditorTools.noun(2, "char", "chars"))
    }

}
