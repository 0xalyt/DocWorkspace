package com.docworkspace.app.core

/**
 * Rows of cells parsed from extraction's tab-separated spreadsheet shape.
 * Ragged rows are padded so every row lines up; trailing empty rows drop.
 * Extraction is presentation data (DECISIONS A-89): this grid is only ever
 * drawn, never written back.
 *
 * Multi-sheet workbooks separate sheets with the extractor's marker line
 * (control byte 0x01 + the sheet name). The marker keeps sheet structure
 * unambiguous even when a cell legitimately holds a line like "Sheet: Budget".
 */
object SpreadsheetRows {
    private const val SHEET_MARKER = '\u0001'

    data class Section(val title: String?, val rows: List<List<String>>)

    fun parseSections(text: String): List<Section>? {
        val lines = text.trimEnd('\n').split('\n')
        if (lines.none { it.contains('\t') }) return null
        val sections = mutableListOf<Section>()
        var title: String? = null
        var current = mutableListOf<List<String>>()
        var width = 0
        fun flush() {
            if (current.isEmpty()) return
            val w = width
            sections += Section(title, current.map { row -> row + List(w - row.size) { "" } })
            current = mutableListOf()
            width = 0
        }
        for (line in lines) {
            if (line.startsWith(SHEET_MARKER)) {
                flush()
                title = line.substring(1)
                continue
            }
            val cells = line.split('\t')
            width = maxOf(width, cells.size)
            current += cells
        }
        flush()
        if (sections.isEmpty()) return null
        return sections
    }
}
