package com.docworkspace.app.ui

import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.DocumentStateResolver
import com.docworkspace.app.data.CacheEntry

/**
 * What a screen reader should say for a row or card. Kept pure and apart from
 * the composables so the words can be tested without a frame — a description
 * that drifts from what the row actually is fails a test, not a person.
 */

internal fun recentRowDescription(entry: CacheEntry, parent: String?, state: DocState?): String {
    val parts = mutableListOf(entry.name)
    if (parent != null) parts += parent
    if (state != null && state != DocState.RECONCILED_WITH_HOST) {
        parts += DocumentStateResolver.label(state)
    }
    return parts.joinToString(", ")
}

internal fun workspaceRowDescription(title: String, body: String): String = "$title, $body"

internal fun attentionRowDescription(title: String, body: String, action: String): String =
    "$title, $body, action: $action"
