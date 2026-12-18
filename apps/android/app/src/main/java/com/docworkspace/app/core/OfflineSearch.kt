package com.docworkspace.app.core

/** Offline inventory search: all typed words must appear in the name or path. */
object OfflineSearch {
    fun matches(name: String, relPath: String, query: String): Boolean {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return true
        val haystack = "$name\n$relPath".lowercase()
        return terms.all(haystack::contains)
    }
}
