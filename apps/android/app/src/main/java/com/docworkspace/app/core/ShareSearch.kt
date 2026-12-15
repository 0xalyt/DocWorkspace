package com.docworkspace.app.core

/**
 * Pure share-wide search behaviour. The network layer supplies a flat file
 * inventory; this object decides what matches and how much of it the phone may
 * honestly show as one bounded result list.
 */
object ShareSearch {
    const val RESULT_LIMIT = 100

    data class Document(
        val name: String,
        val relPath: String,
        val size: Long,
        val mtime: Long,
    )

    data class Result(
        val documents: List<Document>,
        val totalMatches: Int,
        val capped: Boolean,
    )

    fun search(documents: List<Document>, rawQuery: String, limit: Int = RESULT_LIMIT): Result {
        val query = rawQuery.trim().lowercase()
        if (query.isEmpty() || limit <= 0) return Result(emptyList(), 0, false)
        val matches = documents
            .mapNotNull { document ->
                val name = document.name.lowercase()
                val path = document.relPath.lowercase()
                val rank = when {
                    name.startsWith(query) -> 0
                    name.contains(query) -> 1
                    path.contains(query) -> 2
                    else -> return@mapNotNull null
                }
                Triple(rank, document, name)
            }
            .sortedWith(
                compareBy<Triple<Int, Document, String>> { it.first }
                    .thenByDescending { it.second.mtime }
                    .thenBy { it.third },
            )
            .map { it.second }
        return Result(
            documents = matches.take(limit),
            totalMatches = matches.size,
            capped = matches.size > limit,
        )
    }
}
