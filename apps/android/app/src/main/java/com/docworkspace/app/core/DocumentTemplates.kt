package com.docworkspace.app.core

/** Blank document formats that can be created as real, openable files rather than zero-byte impostors. */
object DocumentTemplates {
    private val assets = mapOf(
        ".docx" to "templates/blank.docx",
        ".xlsx" to "templates/blank.xlsx",
        ".pptx" to "templates/blank.pptx",
        ".pdf" to "templates/blank.pdf",
    )

    fun assetForName(name: String): String? {
        val extension = name.substringAfterLast('.', "").lowercase()
        if (extension.isBlank() || extension == name.lowercase()) return null
        return assets[".$extension"]
    }

    fun labelForName(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
        "docx" -> "Word document"
        "xlsx" -> "spreadsheet"
        "pptx" -> "presentation"
        "pdf" -> "PDF"
        else -> null
    }
}
