package com.docworkspace.app.core

import java.io.IOException
import java.net.Inet6Address
import java.io.InterruptedIOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Parsing for the address the phone uses to reach its PC.
 *
 * The address is only a route: identity is the host id plus the pinned
 * certificate, so this must never invent a route that cannot be pinned. Every
 * request is TLS with a certificate check, which is why plain http is refused
 * rather than silently upgraded.
 *
 * A PC answers on several addresses at once (LAN, then any private overlay),
 * so the phone stores the full list as routes. Read-only probes may race them
 * while operations still use one selected route; the practice of a single
 * saved address is what made "same PC, other network" fail until the user
 * knew to edit it by hand.
 */
object HostAddress {
    const val DEFAULT_PORT = 47821

    /** How the active address reaches the same pinned PC. */
    enum class RouteKind { LOCAL_NETWORK, PRIVATE_OVERLAY, CUSTOM_ROUTE, RELAY }

    /**
     * Classifies the route without treating the address as identity. Tailscale's
     * carrier-grade range and `.ts.net` names mean a private overlay; ordinary
     * RFC-1918/link-local/mDNS routes mean the local network. A public address
     * is not called unsafe here — it may be a user-managed VPN or forward — only
     * custom, because the app cannot prove which network carries it.
     */
    fun routeKind(url: String): RouteKind {
        val host = parse(url)
            ?.removePrefix("https://")
            ?.substringBeforeLast(':')
            ?.lowercase()
            ?: return RouteKind.CUSTOM_ROUTE
        if (host.endsWith(".ts.net")) return RouteKind.PRIVATE_OVERLAY
        if (host.endsWith(".local") || host == "localhost") return RouteKind.LOCAL_NETWORK
        if (host.startsWith('[') && host.endsWith(']')) {
            val literal = host.removeSurrounding("[", "]")
            if (literal.startsWith("fd7a:115c:a1e0")) return RouteKind.PRIVATE_OVERLAY
            if (literal.startsWith("fe80")) return RouteKind.LOCAL_NETWORK
            if (literal.startsWith("fc") || literal.startsWith("fd")) return RouteKind.LOCAL_NETWORK
            return RouteKind.CUSTOM_ROUTE
        }
        val parts = host.split('.')
        if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            if (a == 127) return RouteKind.RELAY
            if (a == 10 || a == 192 && b == 168 || a == 172 && b in 16..31 || a == 169 && b == 254) {
                return RouteKind.LOCAL_NETWORK
            }
            if (a == 100 && b in 64..127) return RouteKind.PRIVATE_OVERLAY
        }
        return RouteKind.CUSTOM_ROUTE
    }

    /**
     * Interface evidence reported by the PC. WireGuard commonly uses ordinary
     * RFC-1918 addresses, so the address alone would wrongly call it local.
     * Interface names are hints about transport only; the certificate remains
     * the identity proof.
     */
    fun routeKind(url: String, interfaceName: String?): RouteKind {
        val name = interfaceName.orEmpty().lowercase()
        if ("tailscale" in name || name.startsWith("ts") || "wireguard" in name || name.startsWith("wg")) {
            return RouteKind.PRIVATE_OVERLAY
        }
        return routeKind(url)
    }

    fun routeKindLabel(kind: RouteKind): String = when (kind) {
        RouteKind.LOCAL_NETWORK -> "local network"
        RouteKind.PRIVATE_OVERLAY -> "private network"
        RouteKind.CUSTOM_ROUTE -> "custom route"
        RouteKind.RELAY -> "through the relay"
    }

    /**
     * `pc`, `pc:47821`, `https://pc:47821` and a trailing slash all become
     * `https://pc:port`. Returns null for anything that is not a plain
     * host[:port] — paths, credentials, whitespace, ports outside 1..65535.
     */
    fun parse(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        if (text.startsWith("http://", ignoreCase = true)) return null
        if (text.startsWith("https://", ignoreCase = true)) text = text.substring(8)
        text = text.trimEnd('/')
        if (text.isEmpty() || text.contains('/') || text.contains('@')) return null

        if (text.startsWith('[')) {
            val close = text.indexOf(']')
            if (close <= 1) return null
            val literal = text.substring(1, close)
            if (literal.contains('%')) return null
            val address = runCatching { java.net.InetAddress.getByName(literal) }.getOrNull()
            if (address !is Inet6Address) return null
            val remainder = text.substring(close + 1)
            val portText = when {
                remainder.isEmpty() -> DEFAULT_PORT.toString()
                remainder.startsWith(':') -> remainder.substring(1)
                else -> return null
            }
            val port = portText.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return "https://[${literal.lowercase()}]:$port"
        }
        // Multiple colons without brackets are an ambiguous IPv6 literal, not
        // a hostname plus port. Require the URL-safe bracketed form above.
        if (text.count { it == ':' } > 1) return null

        val colon = text.lastIndexOf(':')
        val host = if (colon > 0) text.substring(0, colon) else text
        val portText = if (colon > 0) text.substring(colon + 1) else DEFAULT_PORT.toString()
        if (host.isEmpty()) return null
        if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' }) return null
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return "https://$host:$port"
    }

    /**
     * The stored route list: the working address first, then the rest of the
     * PC's addresses in the order it reported them. Every entry is re-parsed,
     * so a damaged or foreign stored value can never become a route. The
     * primary address always leads, even for a host saved before routes existed.
     */
    fun routes(primary: String, stored: String?): List<String> {
        val out = mutableListOf<String>()
        parse(primary)?.let { out += it }
        for (part in stored.orEmpty().split('|')) {
            val parsed = parse(part) ?: continue
            if (parsed !in out) out += parsed
        }
        return out
    }

    /** Encodes the full PC route list for storage. [primary] leads the list. */
    fun encodeRoutes(primary: String, urls: List<String>): String {
        val ordered = routes(primary, urls.joinToString("|"))
        return ordered.joinToString("|")
    }

    /** Parses a pipe-separated route list without inventing a primary route. */
    fun routeList(encoded: String?): List<String> =
        encoded.orEmpty().split('|').mapNotNull(::parse).distinct()

    /**
     * Merges routes the PC currently reports with routes already saved on the
     * phone. A manually added Tailnet/forwarded address must not disappear just
     * because the PC cannot see that path through its own interfaces. Routes in
     * [hidden] stay hidden because the person explicitly removed them.
     */
    fun mergeObservedRouteList(
        primary: String,
        reported: List<String>,
        existing: List<String>,
        hidden: List<String> = emptyList(),
    ): List<String> {
        val hiddenSet = hidden.toSet()
        val merged = routes(primary, (reported + existing).joinToString("|"))
        // Relay loopback addresses are ephemeral runtime artifacts of the
        // tunnel on this phone, never facts about the PC: persisting one
        // would save a dead port the moment the process ends. The tunnel
        // re-materialises its own fresh route on every launch instead.
        val visible = merged.filter { it !in hiddenSet && routeKind(it) != RouteKind.RELAY }
        return visible.ifEmpty { listOfNotNull(parse(primary)).filter { routeKind(it) != RouteKind.RELAY } }
    }

    fun mergeObservedRoutes(
        primary: String,
        reported: List<String>,
        existing: List<String>,
        hidden: List<String> = emptyList(),
    ): String = mergeObservedRouteList(primary, reported, existing, hidden).joinToString("|")

    /** Encodes optional interface evidence as stable newline-separated rows. */
    fun encodeRouteMeta(entries: Map<String, String>): String =
        entries.entries
            .filter { HostAddress.parse(it.key) != null }
            .sortedBy { it.key }
            .joinToString("\n") { (url, interfaceName) -> "$url\t${interfaceName.trim()}" }

    fun decodeRouteMeta(encoded: String?): Map<String, String> =
        encoded.orEmpty().lines().mapNotNull { line ->
            val url = line.substringBefore('\t')
            val parsed = parse(url) ?: return@mapNotNull null
            parsed to line.substringAfter('\t', "")
        }.toMap()

    /**
     * True when a failure means "this route did not answer", so the next route
     * may be tried. A wrong certificate, a refusal from the cert pin, an HTTP
     * error from the host itself, and a revoked device are all answers — the
     * PC was reached — so they stop the fallback instead of trying every
     * address and hiding the real problem.
     */
    fun isRouteMiss(error: Throwable): Boolean {
        return when {
            error is InterruptedIOException && error !is java.net.SocketTimeoutException -> false
            error is IOException -> {
                val chain = generateSequence<Throwable>(error) { it.cause }.toList()
                val text = chain.joinToString(" ") { it.message.orEmpty() }.lowercase()
                "fingerprint" !in text && "certificate" !in text
            }
            else -> false
        }
    }

    /**
     * Network-context ordering is an optimization only. A private overlay is
     * tried first when Android currently sees VPN transport; every saved route
     * remains in the list because VPN detection cannot prove which network is correct.
     */
    fun prioritizeRoutes(
        routes: List<String>,
        routeMeta: Map<String, String>,
        vpnActive: Boolean,
    ): List<String> {
        if (!vpnActive) return routes
        val private = routes.filter { routeKind(it, routeMeta[it]) == RouteKind.PRIVATE_OVERLAY }
        if (private.isEmpty()) return routes
        return private + routes.filter { it !in private }
    }


    /**
     * Combines the last answering route with network-context ordering. A stale
     * LAN success must not keep leading after the phone moves onto a VPN, and
     * a stale overlay success must not hide the LAN route after VPN disconnects.
     */
    fun orderRoutesForNetwork(
        routes: List<String>,
        routeMeta: Map<String, String>,
        vpnActive: Boolean,
        lastWorkingRoute: String?,
    ): List<String> {
        val contextOrdered = prioritizeRoutes(routes, routeMeta, vpnActive)
        val networkOrdered = if (!vpnActive) {
            // Android VPN detection is only a hint, but when no VPN is visible
            // an overlay-looking address must not keep leading merely because
            // it answered earlier. Other routes stay in their saved order and
            // overlay routes remain as fallbacks.
            val nonPrivate = contextOrdered.filter { routeKind(it, routeMeta[it]) != RouteKind.PRIVATE_OVERLAY }
            if (nonPrivate.isEmpty()) contextOrdered else nonPrivate + contextOrdered.filter { it !in nonPrivate }
        } else {
            contextOrdered
        }
        if (lastWorkingRoute == null || lastWorkingRoute !in networkOrdered) return networkOrdered
        val leadPrivate = routeKind(lastWorkingRoute, routeMeta[lastWorkingRoute]) == RouteKind.PRIVATE_OVERLAY
        val privateExists = networkOrdered.any { routeKind(it, routeMeta[it]) == RouteKind.PRIVATE_OVERLAY }
        val mismatchedToNetwork = if (vpnActive) {
            privateExists && !leadPrivate
        } else {
            leadPrivate && networkOrdered.size > 1
        }
        if (mismatchedToNetwork) return networkOrdered
        return listOf(lastWorkingRoute) + networkOrdered.filter { it != lastWorkingRoute }
    }

    /**
     * Where a manually entered route belongs in the saved fallback order. A
     * verified route earns the first fallback slot, but proof alone never
     * displaces the route that already serves the current network; network-aware
     * ordering can still choose a private route first when VPN transport appears.
     */
    fun insertionOrder(existing: List<String>, route: String, verified: Boolean): List<String> {
        if (existing.firstOrNull() == route) return existing
        val withoutDuplicate = existing.filter { it != route }
        if (!verified || withoutDuplicate.isEmpty()) return withoutDuplicate + route
        return listOf(withoutDuplicate.first(), route) + withoutDuplicate.drop(1)
    }

    /**
     * Runs [call] against each route in order, stopping at the first answer.
     * Returns the successful value with the route that answered, or rethrows
     * the last route failure when no route answered. A failure that is not a
     * route miss is thrown at once: the PC spoke, and trying other addresses
     * would only delay the truth.
     */
    fun <T> firstRoute(routes: List<String>, call: (String) -> T): Pair<String, T> {
        var last: Throwable? = null
        for (route in routes) {
            try {
                return route to call(route)
            } catch (error: Throwable) {
                if (!isRouteMiss(error)) throw error
                last = error
            }
        }
        throw last ?: IOException("No address is saved for this PC.")
    }

    private class ProbeOutcome<T>(
        val index: Int,
        val route: String,
        val value: T?,
        val error: Throwable?,
    )

    /** Ordered routes get a short chance to answer before a faster fallback wins. */
    private const val ROUTE_PREFERENCE_GRACE_MS = 100L

    // Several probes run at once (connection probe, health, a browse pass),
    // each submitting one task per route. A small fixed pool starves the
    // later routes — including the relay — behind dead addresses hanging out
    // their connect timeouts, which is exactly when the relay matters most.
    private val probeExecutor: ThreadPoolExecutor = ThreadPoolExecutor(
        16,
        16,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        ThreadFactory { runnable ->
            Thread(runnable, "docworkspace-route-probe").apply { isDaemon = true }
        },
    ).apply { allowCoreThreadTimeOut(true) }

    /**
     * Races read-only route probes and returns the first success. This is only
     * for safe probes such as health/roots: never pass an operation whose
     * repetition would be harmful, because losing probes may already be in
     * flight when a winner answers. The ordered route list remains a preference,
     * not a correctness rule — every accepted probe is still pinned to the same
     * certificate — so a fast private-network answer need not wait behind a
     * dead LAN address. A short preference grace only prevents equivalent
     * simultaneous answers from flapping the primary route.
     *
     * If no route succeeds, the earliest non-route-miss in the caller's order
     * wins because it is the most informative truth; otherwise the last ordered
     * miss is rethrown, matching [firstRoute].
     */
    fun <T> firstRouteConcurrent(routes: List<String>, call: (String) -> T): Pair<String, T> {
        if (routes.size <= 1) return firstRoute(routes, call)
        val completions = ArrayBlockingQueue<ProbeOutcome<T>>(routes.size)
        val futures = routes.mapIndexed { index, route ->
            probeExecutor.submit(
                Callable {
                    try {
                        completions.put(ProbeOutcome(index, route, call(route), null))
                    } catch (error: Throwable) {
                        completions.put(ProbeOutcome(index, route, null, error))
                    }
                },
            )
        }
        try {
            val failures = arrayOfNulls<Throwable>(routes.size)
            val completed = BooleanArray(routes.size)
            var completedCount = 0
            var bestSuccess: ProbeOutcome<T>? = null
            var preferenceDeadlineNanos = 0L

            fun success(outcome: ProbeOutcome<T>): Pair<String, T> {
                @Suppress("UNCHECKED_CAST")
                return outcome.route to outcome.value as T
            }

            while (completedCount < routes.size) {
                val outcome = if (bestSuccess == null) {
                    completions.take()
                } else {
                    val remainingMs = ((preferenceDeadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
                    completions.poll(remainingMs, TimeUnit.MILLISECONDS)
                }
                if (outcome == null) break
                if (completed[outcome.index]) continue
                completed[outcome.index] = true
                completedCount++
                if (outcome.error == null) {
                    val best = bestSuccess
                    if (best == null || outcome.index < best.index) {
                        bestSuccess = outcome
                        preferenceDeadlineNanos = System.nanoTime() + ROUTE_PREFERENCE_GRACE_MS * 1_000_000L
                    }
                    val chosen = bestSuccess
                    if (chosen != null && (chosen.index == 0 || (0 until chosen.index).all { completed[it] })) {
                        return success(chosen)
                    }
                } else {
                    failures[outcome.index] = outcome.error
                    val chosen = bestSuccess
                    if (chosen != null && (0 until chosen.index).all { completed[it] }) {
                        return success(chosen)
                    }
                }
            }
            bestSuccess?.let { return success(it) }
            val failuresInOrder = failures.filterNotNull()
            failuresInOrder.firstOrNull { !isRouteMiss(it) }?.let { throw it }
            throw failuresInOrder.lastOrNull() ?: IOException("No address is saved for this PC.")
        } finally {
            futures.forEach { it.cancel(false) }
        }
    }
}
