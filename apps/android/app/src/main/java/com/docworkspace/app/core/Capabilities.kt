package com.docworkspace.app.core

/**
 * Format families shared with the PC's `capability_for`. The host sends the
 * family for every entry; this object is the fallback used for cached entries
 * written by older hosts and for honest labels in the UI.
 *
 * A capability never filters a listing. Unknown formats are shown as
 * "File" and can still be kept offline and opened in another app.
 */
object Capabilities {
    private val IMAGE = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "tif", "tiff", "heic")
    private val AUDIO = setOf("mp3", "wav", "m4a", "flac", "ogg", "aac")
    private val VIDEO = setOf("mp4", "mkv", "mov", "webm", "avi", "m4v")
    private val TEXT = setOf(
        "txt", "md", "markdown", "mdx", "json", "jsonc", "xml", "html", "htm", "xhtml",
        "csv", "tsv", "log", "yaml", "yml", "toml", "ini", "css", "js", "ts", "jsx", "tsx",
        "rs", "py", "java", "kt", "c", "h", "cpp", "hpp", "go", "sh", "sql", "cfg", "conf",
        "tex", "rst",
    )

    const val MAX_EDITABLE_BYTES = 1_500_000L

    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return ""
        return name.substring(dot + 1).lowercase()
    }

    fun forName(name: String): String = when (val ext = extension(name)) {
        "md", "markdown", "mdx" -> "markdown"
        "json", "jsonc" -> "json"
        "xml", "html", "htm", "xhtml" -> "xml"
        "pdf" -> "pdf"
        "doc", "docx" -> "word"
        "xls", "xlsx" -> "spreadsheet"
        "ppt", "pptx" -> "presentation"
        "rtf" -> "rtf"
        in IMAGE -> "image"
        in AUDIO -> "audio"
        in VIDEO -> "video"
        in TEXT -> "text"
        else -> if (ext.isEmpty()) "text" else "binary"
    }

    /** The host is authoritative; a missing field is filled from the name. */
    fun resolve(hostCapability: String, name: String): String =
        hostCapability.ifBlank { forName(name) }

    fun isText(capability: String): Boolean =
        capability in setOf("text", "markdown", "json", "xml")

    /** Version snapshots the PC can honestly show as text: plain text directly,
     * Office documents and PDFs through the same extractors the indexer uses. */
    fun canPreviewVersion(capability: String, name: String): Boolean =
        isText(capability) || extension(name) in setOf("docx", "xlsx", "pptx", "pdf", "rtf")

    fun label(capability: String): String = when (capability) {
        "markdown" -> "Markdown"
        "json" -> "JSON"
        "xml" -> "XML"
        "pdf" -> "PDF"
        "word" -> "Word document"
        "spreadsheet" -> "Spreadsheet"
        "presentation" -> "Presentation"
        "rtf" -> "Rich text"
        "image" -> "Image"
        "audio" -> "Audio"
        "video" -> "Video"
        "text" -> "Text"
        else -> "File"
    }

    /** What the phone can honestly do with this file. */
    fun actionLabel(capability: String, name: String = "", size: Long = -1): String {
        if (canTextPreview(name, size)) return "Preview text or open elsewhere"
        return when (capability) {
            "markdown" -> "Edit and preview"
            "json" -> "Edit with validation"
            "text", "xml" -> "Edit"
            "pdf" -> "View"
            "image" -> "View"
            "word", "spreadsheet", "presentation", "rtf" -> "Open in another app"
            "audio", "video" -> "Play"
            else -> "Open in another app"
        }
    }

    fun canEditInApp(capability: String, size: Long): Boolean =
        isText(capability) && (size <= 0 || size <= MAX_EDITABLE_BYTES)

    /** Read-only formats Android can render/play inside the workspace. */
    fun canViewInApp(capability: String): Boolean =
        capability in setOf("pdf", "image", "audio", "video")

    /** Mirrors the host's binary text-extraction ceiling (32 MiB). The PC
     * indexes text for docx/xlsx/pptx during scans, so these files can be
     * previewed in-app without downloading the original. Legacy doc/xls/ppt
     * have no extraction path on the host. */
    const val MAX_TEXT_PREVIEW_BYTES = 32L * 1024 * 1024
    fun canTextPreview(name: String, size: Long): Boolean =
        extension(name) in setOf("docx", "xlsx", "pptx", "rtf") &&
            size >= 0 && size <= MAX_TEXT_PREVIEW_BYTES

    /** MIME for an external handoff; never used to reinterpret the bytes. */
    fun externalMime(capability: String, hostMime: String, name: String): String {
        // A wildcard or generic type tells the receiving app nothing, so it is
        // replaced with the specific type for this format.
        val host = hostMime.trim()
        val generic = host.isEmpty() || host.endsWith("/*") ||
            host.equals("application/octet-stream", ignoreCase = true) ||
            host.equals("binary/octet-stream", ignoreCase = true)
        if (!generic) return host
        return when (capability) {
            "pdf" -> "application/pdf"
            "markdown" -> "text/markdown"
            "json" -> "application/json"
            "xml" -> "application/xml"
            "word" -> if (extension(name) == "doc") "application/msword" else
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "spreadsheet" -> if (extension(name) == "xls") "application/vnd.ms-excel" else
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "presentation" -> if (extension(name) == "ppt") "application/vnd.ms-powerpoint" else
                "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "rtf" -> "application/rtf"
            "text" -> "text/plain"
            "image" -> when (extension(name)) {
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "bmp" -> "image/bmp"
                "svg" -> "image/svg+xml"
                "tif", "tiff" -> "image/tiff"
                "heic" -> "image/heic"
                else -> "image/jpeg"
            }
            "audio" -> when (extension(name)) {
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "flac" -> "audio/flac"
                "ogg" -> "audio/ogg"
                else -> "audio/mp4"
            }
            "video" -> when (extension(name)) {
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "mov" -> "video/quicktime"
                else -> "video/mp4"
            }
            else -> "application/octet-stream"
        }
    }
}
