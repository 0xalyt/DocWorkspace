package com.docworkspace.app.core

/** Pure naming rules for visible multi-document operations. */
object BatchOperations {

    /** Share-relative folder containing a document. Root documents have an empty parent. */
    fun parentDir(relPath: String, name: String): String {
        val path = relPath.ifBlank { name }
        return path.substringBeforeLast('/', "")
    }

    /**
     * Copying into the source folder needs a distinct duplicate name. Copying
     * to another folder keeps the original name because the destination path
     * is what makes it distinct; the PC still refuses any real collision.
     */
    fun copyName(originalName: String, sourceDir: String, destinationDir: String): String {
        if (sourceDir == destinationDir) {
            val dot = originalName.lastIndexOf('.')
            return if (dot > 0) {
                "${originalName.substring(0, dot)} copy${originalName.substring(dot)}"
            } else {
                "$originalName copy"
            }
        }
        return originalName
    }
}
