package com.docworkspace.app.core

/**
 * Naming rules for a new PC file or folder. Kept pure so the sheet and the
 * tests use exactly the same logic, and close to the host's rules so a valid
 * name here is not refused after it has been queued.
 */
object NewItemName {

    private val FORBIDDEN = setOf('<', '>', ':', '"', '|', '?', '*', '/', '\\')

    private val RESERVED = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )

    /** `.pdf` stays as typed, `pdf` gains the dot, blank means no extension. */
    fun extension(preset: String, custom: String): String {
        val raw = (if (preset == "custom") custom else preset).trim()
        return when {
            raw.isBlank() -> ""
            raw.startsWith(".") -> raw
            else -> ".$raw"
        }
    }

    fun compose(base: String, preset: String, custom: String): String =
        base.trim() + extension(preset, custom)

    /** Null when the full name can be created. */
    fun problem(fullName: String, isFolder: Boolean): String? {
        if (fullName.isBlank()) return "Enter a name."
        if (fullName.length > 240) return "That name is too long for Windows."
        if (fullName == "." || fullName == "..") return "That is not a file name."
        if (fullName.any { it in FORBIDDEN }) return "Windows does not allow < > : \" | ? * or slashes."
        if (fullName.endsWith(".") || fullName.endsWith(" ")) {
            return "A name cannot end with a dot or a space."
        }
        if (!isFolder) {
            val stem = fullName.substringBefore('.').uppercase()
            if (stem in RESERVED) return "$stem is reserved by Windows."
            val ext = fullName.substringAfter('.', "")
            if (ext.any { it.isWhitespace() }) return "An extension cannot contain spaces."
        }
        return null
    }
}
