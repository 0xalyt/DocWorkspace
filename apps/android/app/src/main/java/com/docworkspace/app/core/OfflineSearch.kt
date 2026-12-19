package com.docworkspace.app.core

/** Offline inventory search: all typed words must appear in the name or path. */
object OfflineSearch {
    fun matches(name: String, relPath: String, query: String): Boolean {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return true
        val haystack = "$name\n$relPath".lowercase()
        return terms.all(haystack::contains)
    }

    /**
     * Builds a safe FTS4 MATCH expression from typed text: words reduced to
     * letters and digits, prefix-matched, all required. Stripping everything
     * else is what makes interpolation safe — no quote or operator the user
     * types can survive into the expression.
     */
    fun ftsMatch(query: String): String? {
        val terms = query.trim().split(Regex("\\s+"))
            .map { it.filter(Char::isLetterOrDigit).lowercase() }
            .filter { it.isNotEmpty() }
        if (terms.isEmpty()) return null
        return terms.joinToString(" ") { "$it*" }
    }
}
