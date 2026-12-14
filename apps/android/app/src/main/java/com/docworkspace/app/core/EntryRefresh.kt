package com.docworkspace.app.core

/**
 * Which folders must be re-read after a confirmed entry change on the PC.
 *
 * Pure on purpose: the screen asks "the folder I am looking at", and these
 * functions answer without Compose or Room, so the rules have unit tests.
 * The Windows host is the source of truth — every folder named here is
 * re-fetched from it; nothing is guessed locally.
 */
object EntryRefresh {

    /** Parent folder of a relative path: "Notes/a.txt" -> "Notes", "a.txt" -> "". */
    fun parentOf(relPath: String): String =
        relPath.substringBeforeLast('/', "")

    /**
     * The folder to reload after a rename or move that started in [currentDir]:
     * the folder on screen, where the item was. (The PC's answer names the
     * item's new path, which for a move is a different folder than the one
     * on screen; reloading the answer loaded the item as if it were a folder.)
     */
    fun reloadAfterRenameOrMove(currentDir: String): String = currentDir

    /**
     * The folder to reload after a copy: the destination the copy landed in.
     * Copy creates in [destDir]; when that is the folder on screen the new
     * row appears immediately.
     */
    fun reloadAfterCopy(destDir: String): String = destDir

    /**
     * The folder to reload after a delete: the folder the item was in.
     */
    fun reloadAfterDelete(currentDir: String): String = currentDir

    /**
     * Rows to drop from the visible list at once after a confirmed delete,
     * before the reload confirms the PC's view. A folder delete may also
     * have cached rows below it.
     */
    fun visibleAfterDelete(relPaths: Collection<String>, deletedRelPath: String): List<String> =
        relPaths.filterNot { it == deletedRelPath || it.startsWith("$deletedRelPath/") }

    /**
     * The path a cache row should carry after a confirmed rename/move,
     * including rows below a renamed folder.
     */
    fun repointedPath(relPath: String, oldRelPath: String, newRelPath: String): String? = when {
        relPath == oldRelPath -> newRelPath
        relPath.startsWith("$oldRelPath/") -> newRelPath + relPath.removePrefix(oldRelPath)
        else -> null
    }
}
