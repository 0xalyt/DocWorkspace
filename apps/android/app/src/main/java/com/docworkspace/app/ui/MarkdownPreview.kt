package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A deliberately small Markdown preview.
 *
 * It covers the constructs a phone needs — headings, paragraphs, lists,
 * quotes, fenced code, rules and the common inline spans — and it never
 * rewrites the source. Anything it does not understand stays on screen as
 * literal text, which is the honest failure mode for a preview.
 */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullets(val items: List<String>) : MdBlock
    data class Numbered(val items: List<String>) : MdBlock
    data class Quote(val lines: List<String>) : MdBlock
    data class Code(val text: String) : MdBlock
    object Rule : MdBlock
}

object Markdown {
    private val BULLET = Regex("^[-*+]\\s+")
    private val NUMBERED = Regex("^\\d{1,3}[.)]\\s+")
    private val HEADING = Regex("^#{1,6}\\s+")

    fun parse(source: String): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val paragraph = mutableListOf<String>()
        var i = 0

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks += MdBlock.Paragraph(paragraph.joinToString(" ").trim())
                paragraph.clear()
            }
        }

        while (i < lines.size) {
            val trimmed = lines[i].trim()
            when {
                trimmed.startsWith("```") -> {
                    flushParagraph()
                    i++
                    val code = mutableListOf<String>()
                    while (i < lines.size && !lines[i].trim().startsWith("```")) {
                        code += lines[i]
                        i++
                    }
                    if (i < lines.size) i++
                    blocks += MdBlock.Code(code.joinToString("\n"))
                }

                trimmed.isEmpty() -> {
                    flushParagraph()
                    i++
                }

                HEADING.containsMatchIn(trimmed) -> {
                    flushParagraph()
                    val level = trimmed.takeWhile { it == '#' }.length
                    blocks += MdBlock.Heading(level, trimmed.drop(level).trim())
                    i++
                }

                trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                    flushParagraph()
                    blocks += MdBlock.Rule
                    i++
                }

                trimmed.startsWith(">") -> {
                    flushParagraph()
                    val quote = mutableListOf<String>()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        quote += lines[i].trim().removePrefix(">").trim()
                        i++
                    }
                    blocks += MdBlock.Quote(quote)
                }

                BULLET.containsMatchIn(trimmed) -> {
                    flushParagraph()
                    val items = mutableListOf<String>()
                    while (i < lines.size && BULLET.containsMatchIn(lines[i].trim())) {
                        items += lines[i].trim().replaceFirst(BULLET, "").trim()
                        i++
                    }
                    blocks += MdBlock.Bullets(items)
                }

                NUMBERED.containsMatchIn(trimmed) -> {
                    flushParagraph()
                    val items = mutableListOf<String>()
                    while (i < lines.size && NUMBERED.containsMatchIn(lines[i].trim())) {
                        items += lines[i].trim().replaceFirst(NUMBERED, "").trim()
                        i++
                    }
                    blocks += MdBlock.Numbered(items)
                }

                else -> {
                    paragraph += trimmed
                    i++
                }
            }
        }
        flushParagraph()
        return blocks
    }

    /**
     * Inline spans. The source markers are removed and the text is styled; no
     * colour is invented here, the caller passes the theme's own values.
     */
    fun inline(
        text: String,
        codeBackground: Color = Color.Transparent,
        linkColor: Color = Color.Unspecified,
    ): AnnotatedString = buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end > i + 2) {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                            append(text.substring(i + 2, end))
                        }
                        i = end + 2
                    } else {
                        append(text[i]); i++
                    }
                }

                text.startsWith("__", i) -> {
                    val end = text.indexOf("__", i + 2)
                    if (end > i + 2) {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                            append(text.substring(i + 2, end))
                        }
                        i = end + 2
                    } else {
                        append(text[i]); i++
                    }
                }

                text.startsWith("~~", i) -> {
                    val end = text.indexOf("~~", i + 2)
                    if (end > i + 2) {
                        withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                            append(text.substring(i + 2, end))
                        }
                        i = end + 2
                    } else {
                        append(text[i]); i++
                    }
                }

                text[i] == '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i + 1) {
                        withStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                background = codeBackground,
                            ),
                        ) {
                            append(text.substring(i + 1, end))
                        }
                        i = end + 1
                    } else {
                        append(text[i]); i++
                    }
                }

                text[i] == '[' -> {
                    val close = text.indexOf("](", i)
                    val end = if (close > i) text.indexOf(')', close + 2) else -1
                    if (close > i && end > close) {
                        withStyle(SpanStyle(color = linkColor)) {
                            append(text.substring(i + 1, close))
                        }
                        i = end + 1
                    } else {
                        append(text[i]); i++
                    }
                }

                text[i] == '*' && i + 1 < text.length -> {
                    val end = text.indexOf('*', i + 1)
                    if (end > i + 1) {
                        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                            append(text.substring(i + 1, end))
                        }
                        i = end + 1
                    } else {
                        append(text[i]); i++
                    }
                }

                else -> {
                    append(text[i]); i++
                }
            }
        }
    }
}

@Composable
fun MarkdownView(source: String, modifier: Modifier = Modifier) {
    val blocks = remember(source) { Markdown.parse(source) }
    val codeBackground = DocColors.Inset
    val linkColor = DocColors.Accent

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (blocks.isEmpty()) {
            Text(
                "Nothing to preview yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = DocColors.Faint,
            )
            return@Column
        }
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> Text(
                    Markdown.inline(block.text, codeBackground, linkColor),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.displaySmall
                        2 -> MaterialTheme.typography.headlineSmall
                        3 -> MaterialTheme.typography.titleLarge
                        else -> MaterialTheme.typography.titleMedium
                    },
                    color = DocColors.Foreground,
                    modifier = Modifier.padding(top = if (block.level <= 2) 6.dp else 2.dp),
                )

                is MdBlock.Paragraph -> Text(
                    Markdown.inline(block.text, codeBackground, linkColor),
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                    color = DocColors.Foreground,
                )

                is MdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    block.items.forEach { item ->
                        Row(verticalAlignment = Alignment.Top) {
                            Text(
                                "•",
                                style = MaterialTheme.typography.bodyLarge,
                                color = DocColors.Faint,
                                modifier = Modifier.width(18.dp),
                            )
                            Text(
                                Markdown.inline(item, codeBackground, linkColor),
                                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp),
                                color = DocColors.Foreground,
                            )
                        }
                    }
                }

                is MdBlock.Numbered -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    block.items.forEachIndexed { index, item ->
                        Row(verticalAlignment = Alignment.Top) {
                            Text(
                                "${index + 1}.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = DocColors.Faint,
                                modifier = Modifier.width(22.dp),
                            )
                            Text(
                                Markdown.inline(item, codeBackground, linkColor),
                                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp),
                                color = DocColors.Foreground,
                            )
                        }
                    }
                }

                is MdBlock.Quote -> Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(DocColors.Subtle)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    block.lines.filter { it.isNotEmpty() }.forEach { line ->
                        Text(
                            Markdown.inline(line, codeBackground, linkColor),
                            style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                            color = DocColors.Muted,
                        )
                    }
                }

                is MdBlock.Code -> Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(DocColors.Inset)
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                ) {
                    Text(
                        block.text,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            lineHeight = 19.sp,
                        ),
                        color = DocColors.Foreground,
                    )
                }

                MdBlock.Rule -> Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(DocColors.Border),
                )
            }
        }
    }
}

/** Write / Preview switch, shown only for Markdown documents. */
@Composable
fun MarkdownModeToggle(preview: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(DocColors.Subtle)
            .padding(2.dp),
    ) {
        ModeOption("Write", !preview) { onChange(false) }
        ModeOption("Preview", preview) { onChange(true) }
    }
}

@Composable
private fun ModeOption(label: String, active: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = if (active) DocColors.Foreground else DocColors.Muted,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (active) DocColors.Elevated else Color.Transparent)
            .pressable(label = label, onClick = onClick)
            .heightIn(min = 36.dp)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    )
}
