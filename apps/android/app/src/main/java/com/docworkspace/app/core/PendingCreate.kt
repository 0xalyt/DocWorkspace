package com.docworkspace.app.core

/** Presentation-only rules for durable create rows; ownership is never inherited from the folder currently on screen. */
object PendingCreate {
    /** A create belongs only in the exact share/folder it will write to. */
    fun belongsIn(
        opRootId: String,
        opDirPath: String,
        visibleRootId: String?,
        visibleDirPath: String,
    ): Boolean = visibleRootId != null &&
        opRootId == visibleRootId &&
        opDirPath.trim('/') == visibleDirPath.trim('/')

    fun destination(
        rootNamesById: Map<String, String>,
        rootId: String,
        dirPath: String,
        fileName: String,
    ): String = listOfNotNull(
        rootNamesById[rootId] ?: "Unknown share",
        dirPath.ifBlank { null },
        fileName.ifBlank { null },
    ).joinToString(" / ")
}
