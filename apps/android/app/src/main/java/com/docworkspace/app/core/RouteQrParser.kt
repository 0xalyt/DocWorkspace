package com.docworkspace.app.core

/** Route QR codes are transport hints only; pairing identity remains the pinned certificate. */
object RouteQrParser {
    fun parse(contents: String): String? {
        val trimmed = contents.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        // A route QR is intentionally just the URL. Pairing QR JSON contains a
        // device code and belongs to onboarding, not route management.
        return if (trimmed.indexOfAny(charArrayOf('\n', '\r', ' ', '\t')) == -1) trimmed else null
    }
}
