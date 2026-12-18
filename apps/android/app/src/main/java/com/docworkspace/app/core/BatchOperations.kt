package com.docworkspace.app.core

/** Pure naming and wording rules for visible multi-item operations. */
object BatchOperations {

    /** Minimal shape needed to decide whether a visible row can join a batch. */
    data class SelectableItem(
        val relPath: String,
        val isDir: Boolean,
        val missing: Boolean,
        val hasFileId: Boolean,
    )

    /**
     * Batch selection never invents rows that are not represented to the user:
     * folders need only their stable path, while documents need the host file id
     * used by offline/file actions. Missing rows are explanatory, not operands.
     */
    fun selectablePaths(items: List<SelectableItem>): Set<String> =
        items.filter { !it.missing && (it.isDir || it.hasFileId) }
            .map { it.relPath }
            .toSet()

    /** Plain noun for a mixed visible selection. */
    fun selectionNoun(fileCount: Int, folderCount: Int): String = when {
        fileCount == 1 && folderCount == 0 -> "document"
        fileCount == 0 && folderCount == 1 -> "folder"
        folderCount == 0 -> "documents"
        fileCount == 0 -> "folders"
        else -> "items"
    }

    /** Share-relative folder containing a document. Root documents have an empty parent. */
    fun parentDir(relPath: String, name: String): String {
        val path = relPath.ifBlank { name }
        return path.substringBeforeLast('/', "")
    }

    /** True when [path] is [ancestor] itself or one of its descendants. */
    fun sameOrInside(path: String, ancestor: String): Boolean {
        val cleanPath = path.trim('/')
        val cleanAncestor = ancestor.trim('/')
        return cleanAncestor.isNotEmpty() &&
            (cleanPath == cleanAncestor || cleanPath.startsWith("$cleanAncestor/"))
    }

    /**
     * Copying into the source folder needs a distinct duplicate name. Copying
     * to another folder keeps the original name because the destination path
     * is what makes it distinct; the PC still refuses any real collision.
     */
    fun copyName(originalName: String, sourceDir: String, destinationDir: String, isDir: Boolean = false): String {
        if (sourceDir == destinationDir) {
            if (isDir) return "$originalName copy"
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
