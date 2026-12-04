package com.docworkspace.app

import com.docworkspace.app.ui.Markdown
import com.docworkspace.app.ui.MdBlock
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {

    @Test
    fun headingsCarryTheirLevel() {
        val blocks = Markdown.parse("# Title\n\n### Detail")
        assertEquals(2, blocks.size)
        assertEquals(MdBlock.Heading(1, "Title"), blocks[0])
        assertEquals(MdBlock.Heading(3, "Detail"), blocks[1])
    }

    @Test
    fun bulletsGroupUntilTheListEnds() {
        val blocks = Markdown.parse("- one\n- two\n\nAfter")
        assertEquals(MdBlock.Bullets(listOf("one", "two")), blocks[0])
        assertEquals(MdBlock.Paragraph("After"), blocks[1])
    }

    @Test
    fun orderedListsAreNumberedSeparately() {
        val blocks = Markdown.parse("1. first\n2) second")
        assertEquals(MdBlock.Numbered(listOf("first", "second")), blocks[0])
    }

    @Test
    fun fencedCodeIsPreservedVerbatim() {
        val blocks = Markdown.parse("```kotlin\nval x = 1\n\nval y = 2\n```")
        assertEquals(1, blocks.size)
        assertEquals("val x = 1\n\nval y = 2", (blocks[0] as MdBlock.Code).text)
    }

    @Test
    fun quotesKeepTheirLines() {
        val blocks = Markdown.parse("> first\n> second")
        assertEquals(MdBlock.Quote(listOf("first", "second")), blocks[0])
    }

    @Test
    fun softLinesJoinIntoOneParagraph() {
        val blocks = Markdown.parse("one\ntwo\n\nthree")
        assertEquals(listOf(MdBlock.Paragraph("one two"), MdBlock.Paragraph("three")), blocks)
    }

    @Test
    fun inlineSpansRemoveTheirMarkers() {
        assertEquals(
            "bold italic code link",
            Markdown.inline("**bold** *italic* `code` [link](https://example.com)").text,
        )
    }

    @Test
    fun unknownMarkdownStaysVisibleAsText() {
        val blocks = Markdown.parse("| a | b |\n| - | - |")
        assertEquals(1, blocks.size)
        assertEquals(MdBlock.Paragraph("| a | b | | - | - |"), blocks[0])
    }

    @Test
    fun rulesAreTheirOwnBlock() {
        val blocks = Markdown.parse("Before\n\n---\n\nAfter")
        assertEquals(
            listOf(MdBlock.Paragraph("Before"), MdBlock.Rule, MdBlock.Paragraph("After")),
            blocks,
        )
    }
}
