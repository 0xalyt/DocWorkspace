package com.docworkspace.app.core

import com.docworkspace.app.net.RootDto

/**
 * Whether the folder list on Home is live, a truthful last-known snapshot, or
 * simply unknown. Home must never turn an offline read failure into
 * "nothing is shared yet": those are different facts.
 */
enum class HomeRootsState { LIVE, CACHED, UNAVAILABLE }

data class HomeRoots(
    val roots: List<RootDto>,
    val state: HomeRootsState,
)

object HomeRootResolver {
    fun resolve(live: List<RootDto>?, cached: List<RootDto>): HomeRoots = when {
        live != null -> HomeRoots(live, HomeRootsState.LIVE)
        cached.isNotEmpty() -> HomeRoots(cached, HomeRootsState.CACHED)
        else -> HomeRoots(emptyList(), HomeRootsState.UNAVAILABLE)
    }
}
