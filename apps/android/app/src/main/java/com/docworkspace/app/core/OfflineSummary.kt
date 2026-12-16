package com.docworkspace.app.core

/** User-facing summary of bytes present locally; pinned protection is separate from cache presence. */
object OfflineSummary {
    fun subtitle(pinnedCount: Int, totalCount: Int, totalBytes: Long): String {
        if (totalCount <= 0) return "Nothing kept on this phone yet"
        val bytes = StoragePolicy.formatBytes(totalBytes)
        val copies = count(totalCount, "copy", "copies")
        return if (pinnedCount <= 0) {
            "Nothing kept offline · $copies cached · $bytes on this phone"
        } else {
            "${count(pinnedCount, "copy", "copies")} kept offline · $copies · $bytes on this phone"
        }
    }

    private fun count(value: Int, singular: String, plural: String): String =
        if (value == 1) "1 $singular" else "$value $plural"
}
