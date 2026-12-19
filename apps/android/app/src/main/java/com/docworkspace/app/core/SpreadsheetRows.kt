package com.docworkspace.app.core

/**
 * Rows of cells parsed from extraction's tab-separated spreadsheet shape.
 * Ragged rows are padded so every row lines up; trailing empty rows drop.
 * Extraction is presentation data (DECISIONS A-89): this grid is only ever
 * drawn, never written back.
 */
object SpreadsheetRows {
    fun parse(text: String): List<List<String>>? {
        val lines = text.trimEnd('\n').split('\n')
        if (lines.none { it.contains('\t') }) return null
        val rows = lines.map { it.split('\t') }
        val width = rows.maxOf { it.size }
        if (width < 2) return null
        return rows.map { row -> row + List(width - row.size) { "" } }
    }
}
