package com.docworkspace.app.core

/**
 * What unpair must not silently destroy. The PC pairing boundary is a
 * privacy boundary — everything document-derived leaves with it — but bytes
 * the person wrote or kept are not the PC's to take. Before the wipe, the
 * rescue carries them to a place that survives: app-private storage the
 * person can browse, export or deliberately erase.
 */
object RescuePlan {

    /** A safe relative path inside the rescue folder: no traversal, no absolutes. */
    fun safeRelative(relPath: String, fallback: String): String {
        val parts = relPath.split('/', '\\')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map { it.replace(Regex("[^A-Za-z0-9._ -]"), "_") }
        if (parts.isEmpty()) return fallback
        return parts.joinToString("/")
    }

    /** Drafts only matter when their content diverges from what the PC already had. */
    fun draftHasUnsentWork(content: String): Boolean = content.isNotEmpty()

    /**
     * The name a rescued edit wears beside the file it belongs to, so both
     * can sit in one folder without collision and the relationship reads
     * at a glance.
     */
    fun unsentName(relPath: String): String {
        val clean = safeRelative(relPath, "unsent-edit")
        val slash = clean.lastIndexOf('/')
        val dir = if (slash >= 0) clean.substring(0, slash + 1) else ""
        val file = if (slash >= 0) clean.substring(slash + 1) else clean
        val stem = file.substringBeforeLast('.', file)
        return "$dir$stem.unsent.txt"
    }
}
