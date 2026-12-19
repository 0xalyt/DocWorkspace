package com.docworkspace.app.core

/** Display cap for a version preview; the backup itself remains whole on the PC. */
object VersionPreviewPolicy {
    const val CHARACTER_LIMIT = 4_000

    fun visibleText(text: String): String = text.take(CHARACTER_LIMIT).trimEnd('\n')

    fun isTruncated(text: String): Boolean = text.length > CHARACTER_LIMIT
}
