package com.docworkspace.app.core

import java.io.File

/**
 * Rich text is mostly document text wearing control words. This reader keeps
 * literal characters, turns paragraph marks into newlines, decodes byte escapes and unicode control words, and drops the groups that are formatting metadata
 * rather than content (font tables, color tables, stylesheets, embedded
 * objects). Extraction is presentation data (DECISIONS A-89): it is only ever
 * drawn, never written back. Same rules as the host extractor, so a pinned
 * copy reads the same with or without the PC.
 */
object RtfText {
    private val SKIP_GROUPS = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "header",
        "footer", "footnote", "annotation", "xmlnstbl", "listtable", "listoverridetable",
        "datastore", "themedata", "colorschememapping", "latentstyles", "generator",
    )

    fun extract(file: File, maxChars: Int): Pair<String, Boolean>? {
        if (!file.isFile || file.length() <= 0 || file.length() > 32 * 1024 * 1024) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (!bytes.copyOfRange(0, minOf(5, bytes.size)).contentEquals(byteArrayOf('{'.code.toByte(), '\\'.code.toByte(), 'r'.code.toByte(), 't'.code.toByte(), 'f'.code.toByte()))) {
            return null
        }
        val out = StringBuilder()
        val skipDepth = ArrayDeque<Boolean>()
        skipDepth.addLast(false)
        var i = 0
        var truncated = false
        fun skipped() = skipDepth.any { it }
        while (i < bytes.size) {
            val byte = bytes[i].toInt() and 0xFF
            i++
            when (byte) {
                '{'.code -> skipDepth.addLast(false)
                '}'.code -> {
                    skipDepth.removeLastOrNull()
                    if (skipDepth.isEmpty()) break
                }
                '\\'.code -> {
                    if (i >= bytes.size) break
                    val next = bytes[i].toInt() and 0xFF
                    val nextChar = next.toChar()
                    if (nextChar.isLetter()) {
                        val start = i
                        while (i < bytes.size && (bytes[i].toInt() and 0xFF).toChar().isLetter()) i++
                        val word = String(bytes, start, i - start)
                        var value = 0L
                        var hasValue = false
                        var negative = false
                        if (i < bytes.size && bytes[i] == '-'.code.toByte()) {
                            negative = true
                            i++
                        }
                        while (i < bytes.size && (bytes[i].toInt() and 0xFF).toChar().isDigit()) {
                            value = value * 10 + (bytes[i] - '0'.code.toByte())
                            hasValue = true
                            i++
                        }
                        if (negative) value = -value
                        if (i < bytes.size && bytes[i] == ' '.code.toByte()) i++
                        if (word in SKIP_GROUPS) {
                            if (skipDepth.isNotEmpty()) {
                                skipDepth.removeLast()
                                skipDepth.addLast(true)
                            }
                            continue
                        }
                        if (skipped()) continue
                        when (word) {
                            "par", "line" -> out.append('\n')
                            "tab" -> out.append('\t')
                            "u" -> if (hasValue) {
                                val code = if (value < 0) value + 65536 else value
                                if (code in 0..0x10FFFF) out.append(code.toInt().toChar())
                                // \uN carries one fallback byte or escape.
                                if (i < bytes.size && bytes[i] == ' '.code.toByte()) {
                                    i++
                                } else if (i < bytes.size && bytes[i] == '\\'.code.toByte()) {
                                    i++
                                    while (i < bytes.size && bytes[i] != '{'.code.toByte() && bytes[i] != '}'.code.toByte() && bytes[i] != ' '.code.toByte()) i++
                                }
                            }
                        }
                    } else if (nextChar == '\'' && i + 2 < bytes.size) {
                        val hex = String(bytes, i + 1, 2)
                        val v = hex.toIntOrNull(16)
                        i += 3
                        if (v != null && !skipped()) out.append(v.toChar())
                    } else {
                        i++
                        if (!skipped() && (nextChar == '{' || nextChar == '}' || nextChar == '\\')) {
                            out.append(nextChar)
                        }
                    }
                }
                '\n'.code, '\r'.code -> {}
                else -> if (!skipped()) out.append(byte.toChar())
            }
            if (out.length > maxChars) {
                truncated = true
                out.setLength(maxChars)
                break
            }
        }
        return out.toString() to truncated
    }
}
