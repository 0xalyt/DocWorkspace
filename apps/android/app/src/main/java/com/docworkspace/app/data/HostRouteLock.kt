package com.docworkspace.app.data

import com.docworkspace.app.core.HostAddress
import com.docworkspace.app.net.HealthDto
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-wide ordering point for route-list mutations. Foreground probes,
 * WorkManager sync and Settings can otherwise merge a stale host row over a
 * route the person has just added or removed.
 */
object HostRouteLock {
    val mutex = Mutex()
}

/** Shared persistence rules for routes learned from the pinned PC. */
object HostRouteStore {
    fun healthRouteMeta(health: HealthDto): Map<String, String> =
        health.routeInfo.mapNotNull { info ->
            HostAddress.parse(info.url)?.let { it to info.interfaceName }
        }.filter { it.second.isNotBlank() }.toMap()

    private fun mergedRouteMeta(host: HostEntity, health: HealthDto): String {
        val merged = HostAddress.decodeRouteMeta(host.routeMeta) + healthRouteMeta(health)
        return HostAddress.encodeRouteMeta(merged)
    }

    /**
     * Persists routes learned from a successful probe against the newest host
     * row. Re-reading under the route lock prevents an in-flight probe from
     * resurrecting a route the person removed while the network request was
     * waiting.
     */
    suspend fun persistObservedRoutes(db: AppDatabase, route: String, health: HealthDto) {
        HostRouteLock.mutex.withLock {
            val current = db.hostDao().first() ?: return@withLock
            val mergedRoutes = HostAddress.mergeObservedRouteList(
                route,
                health.urls,
                HostAddress.routes(current.baseUrl, current.routes),
                HostAddress.routeList(current.hiddenRoutes),
            )
            val merged = mergedRoutes.joinToString("|")
            val routeMeta = mergedRouteMeta(current, health)
            if ((merged.isNotBlank() && merged != current.routes) || routeMeta != current.routeMeta) {
                db.hostDao().insert(
                    current.copy(
                        baseUrl = mergedRoutes.firstOrNull() ?: route,
                        routes = merged.ifBlank { current.routes },
                        routeMeta = routeMeta,
                    ),
                )
            } else if (route != current.baseUrl && route in mergedRoutes) {
                db.hostDao().insert(current.copy(baseUrl = route))
            }
        }
    }
}
