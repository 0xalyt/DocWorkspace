package com.docworkspace.app.core

/**
 * Large folders are lazy only while their visible order is exactly the host's
 * paginated Name order. Local filters and client-owned orderings need the whole
 * folder before they can be truthful.
 */
object FolderPaging {
    const val PREFETCH_REMAINING_ITEMS = 30

    fun requiresCompleteListing(
        query: String,
        typeFilter: String,
        sort: String,
        shareSearchActive: Boolean,
    ): Boolean =
        !shareSearchActive && (query.isNotBlank() || typeFilter != "all" || sort != "name")
}
