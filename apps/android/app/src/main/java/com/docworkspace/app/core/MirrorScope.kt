package com.docworkspace.app.core

/** Share-relative membership rules for an offline mirror scope. */
object MirrorScope {
    /**
     * True when [relPath] belongs inside [dirPath]. An empty scope is the whole
     * share. The boundary test is path-aware, so `Photos` never contains
     * `Photos-archive/a.jpg`.
     */
    fun containsPath(dirPath: String, relPath: String): Boolean {
        val scope = dirPath.trim('/')
        if (scope.isEmpty()) return true
        val path = relPath.trim('/')
        return path == scope || path.startsWith("$scope/")
    }
}
