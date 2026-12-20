package com.docworkspace.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.docworkspace.app.core.DocSignals
import com.docworkspace.app.core.DocumentTemplates
import com.docworkspace.app.core.ExternalEditPolicy
import com.docworkspace.app.core.HostAddress
import com.docworkspace.app.core.ImportPlan
import com.docworkspace.app.core.RemotePhoneAccess
import com.docworkspace.app.core.NewItemName
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.DocumentStateResolver
import com.docworkspace.app.core.OutboxState
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.core.ThumbnailCache
import com.docworkspace.app.net.AllFilesResponse
import com.docworkspace.app.net.ApiException
import com.docworkspace.app.net.EntryDto
import com.docworkspace.app.net.FailureKind
import com.docworkspace.app.net.FolderDeletionDto
import com.docworkspace.app.net.FolderStatsDto
import com.docworkspace.app.net.HostApi
import com.docworkspace.app.net.HealthDto
import com.docworkspace.app.net.HostDiscovery
import com.docworkspace.app.net.HostFailure
import com.docworkspace.app.net.PinnedCertificateChange
import com.docworkspace.app.net.IndexStateDto
import com.docworkspace.app.net.OpPushRequest
import com.docworkspace.app.net.OpResult
import com.docworkspace.app.net.RecoverableDeleteDto
import com.docworkspace.app.net.PROTO_VERSION
import com.docworkspace.app.net.PurgeRecoveryResponse
import com.docworkspace.app.net.RootDto
import com.docworkspace.app.net.TreeResponse
import com.docworkspace.app.net.VersionContentDto
import com.docworkspace.app.net.VersionDto
import com.docworkspace.app.sync.MirrorEngine
import com.docworkspace.app.sync.SyncEngine
import com.docworkspace.app.sync.SyncWorker
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files as NioFiles
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** The result of checking whether the paired PC is genuinely usable now. */
sealed class ConnectionProbe {
    data class Online(val route: String, val health: HealthDto) : ConnectionProbe()
    data class Refused(val route: String, val failure: HostFailure) : ConnectionProbe()
    data class Unreachable(val failure: HostFailure) : ConnectionProbe()
}

/** Carries the route behind an authenticated refusal through the parallel probe race. */
private class RouteRefusal(val route: String, val failure: Throwable) : Exception(failure)


/** How a manually entered route fared when it was saved. */
data class RouteAddition(
    val url: String,
    val verified: Boolean,
    val alreadySaved: Boolean,
)

/** Result of checking one saved or manually entered route without changing it. */
data class RouteTest(
    val url: String,
    val verified: Boolean,
    val privateNetwork: Boolean,
    val detail: String?,
)

/**
 * Re-pairing may repair the credential for exactly the same pinned workspace.
 * It must never become a silent way to point preserved offline work at another
 * PC or at a certificate the person has not chosen to trust.
 */
internal fun validatePairingIdentity(
    previous: HostEntity?,
    hostId: String,
    fingerprint: String,
    approvedCertificateChange: PinnedCertificateChange? = null,
) {
    if (previous != null && previous.id != hostId) {
        throw HostFailure(
            kind = FailureKind.ACCESS,
            title = "This phone is still paired with another PC",
            detail = "The scan reached a different workspace. Pairing it here would mix that PC with offline copies and drafts from ${previous.name}.",
            action = "Sync or copy any unsent work first. Changing PCs still requires the explicit unpair step.",
            canRetry = false,
        )
    }
    if (previous != null && previous.fingerprint != fingerprint) {
        val change = PinnedCertificateChange(
            hostId = previous.id,
            previousFingerprint = previous.fingerprint,
            nextFingerprint = fingerprint,
        )
        if (approvedCertificateChange != change) {
            throw HostFailure(
                kind = FailureKind.ACCESS,
                title = "The PC identity changed",
                detail = "The workspace id matches this phone, but the certificate does not. That can happen after reinstalling the PC app, or if another device is impersonating it.",
                action = "Check the fingerprint shown on the PC. Trust the new key only when you know why it changed.",
                canRetry = false,
                needsPairing = true,
                certificateChange = change,
            )
        }
    }
}

class Repository(
    context: Context,
    private val db: AppDatabase,
    private val files: FileStore,
    private val secrets: SecureStore,
    private val tokenForHost: (String) -> String? = { hostId -> secrets.token(hostId) },
) {
    private val appContext = context.applicationContext
    private val shareIntakePrefs = appContext.getSharedPreferences("docworkspace_share_intake", Context.MODE_PRIVATE)
    private val remoteAccess = RemoteAccessStore(context)

    /** Mirror transfers belong to the application, not to the sheet that started them. */
    private val mirrorWorkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Serialises journal writes with queueing so an autosave cannot slip between. */
    private val draftLock = DraftJournalLock.mutex

    /** Import copying and orphan cleanup must never see each other's half-written state. */
    private val importLock = Mutex()

    /** One external-edit session per document; copying, scanning, queueing and discard are one ownership boundary. */
    private val externalEditLock = Mutex()

    /** Thumbnails are opportunistic derived previews; a small concurrency bound overlaps TLS/network waits without turning scrolling into a host decode storm. */
    private val thumbnailPermits = Semaphore(3)
    private val thumbnailNoPreview = mutableMapOf<String, Long>()

    /**
     * Writes are versioned at the moment a save is requested. A slow autosave
     * that loses the lock race to an explicit save must not overwrite newer
     * bytes with the older snapshot it was carrying.
     */
    private val draftVersion = AtomicLong(0)
    private val lastDraftVersion = mutableMapOf<String, Long>()

    private fun nextDraftVersion(): Long = draftVersion.incrementAndGet()

    val engine = SyncEngine(db, files) { api() }

    /** The address that last answered, for status text and Settings. */
    @Volatile
    private var workingRoute: String? = null

    fun currentRoute(): String? = workingRoute

    /**
     * An authenticated media streaming target on the current route: the pinned
     * TLS client plus the content URL. Playback is presentation only — nothing
     * streamed is stored or presented as the verified original, exactly like a
     * PC preview. Null when no PC is paired.
     */
    class StreamTarget(val url: String, val client: okhttp3.OkHttpClient, val token: String?)

    suspend fun streamTarget(fileId: String): StreamTarget? = withContext(Dispatchers.IO) {
        val host = db.hostDao().first() ?: return@withContext null
        val route = (workingRoute ?: host.baseUrl).trimEnd('/')
        StreamTarget(
            url = "$route/v1/file/$fileId/content",
            client = com.docworkspace.app.net.HostApiClientFactory.client(host.fingerprint, 8_000, 30_000),
            token = secrets.token(host.id),
        )
    }

    /**
     * Builds a client for one route to the paired PC. Identity is the pinned
     * certificate, never the address, so every route reaches the same PC.
     */
    private fun clientFor(host: HostEntity, route: String, token: String): HostApi =
        HostApi(route, host.fingerprint, token)

    /**
     * Tries each saved route in order until the PC answers, then remembers
     * the working one for the next call. A wrong certificate or a revoked
     * device stops the tries: the PC was reached, and the real cause must be
     * reported, not hidden behind a tour of addresses.
     */
    private suspend fun <T> withRoute(block: (HostApi) -> T): T = withContext(Dispatchers.IO) {
        val host = db.hostDao().first() ?: throw IllegalStateException("Pair with a PC first.")
        val token = secrets.token(host.id) ?: throw IllegalStateException("Pair with a PC first.")
        val direct = HostAddress.routes(host.baseUrl, host.routes)
        val relayRoute = relayLoopbackRoute(host)
        val routes = if (relayRoute != null && relayRoute !in direct) direct + relayRoute else direct
        val first = run {
            val lead = workingRoute
            if (lead != null && lead in routes) listOf(lead) + routes.filter { it != lead } else routes
        }
        val (route, value) = HostAddress.firstRoute(first) { clientFor(host, it, token).let(block) }
        if (route != workingRoute) {
            workingRoute = route
            HostRouteLock.mutex.withLock {
                val current = db.hostDao().first()
                if (current != null) {
                    val known = HostAddress.routes(current.baseUrl, current.routes)
                    if (route in known) {
                        db.hostDao().insert(current.copy(baseUrl = route, routes = known.joinToString("|")))
                    }
                }
            }
        }
        value
    }

    /**
     * Bulk downloads for a whole share. The quota is read at call time, so
     * raising the limit in Settings takes effect on the very next file.
     */
    val mirror = MirrorEngine(db, files, { api() }, { secrets.storageQuotaBytes })

    private fun orderedRoutes(host: HostEntity): List<String> {
        val direct = HostAddress.orderRoutesForNetwork(
            HostAddress.routes(host.baseUrl, host.routes),
            HostAddress.decodeRouteMeta(host.routeMeta),
            vpnActive = runCatching { RemotePhoneAccess.isVpnActive(appContext) }.getOrDefault(false),
            lastWorkingRoute = workingRoute,
        )
        val relayRoute = relayLoopbackRoute(host)
        return if (relayRoute != null && relayRoute !in direct) direct + relayRoute else direct
    }

    /**
     * The relay materializes as a loopback route when one is configured. The
     * pinned client cannot tell it apart from any other address — the same
     * certificate answers, because the tunnel only carries the end-to-end
     * session. Direct routes keep their lead; the relay is the honest last
     * resort that makes "away from home" work at all.
     */
    private fun relayLoopbackRoute(host: HostEntity): String? {
        val address = relayAddress() ?: return null
        val tunnel = com.docworkspace.app.net.RelayTunnel.shared(address, host.fingerprint) ?: return null
        return tunnel.loopbackUrl
    }

    /** The keep-on-phone nudge is a suggestion, not a subscription: once the
     * person dismisses it for a share, it never asks again. */
    fun isKeepNudgeDismissed(rootId: String): Boolean =
        appContext.getSharedPreferences("docworkspace", Context.MODE_PRIVATE)
            .getBoolean("keep_nudge_dismissed_$rootId", false)

    fun dismissKeepNudge(rootId: String) {
        appContext.getSharedPreferences("docworkspace", Context.MODE_PRIVATE)
            .edit().putBoolean("keep_nudge_dismissed_$rootId", true).apply()
    }

    private fun relayAddress(): String? =
        appContext.getSharedPreferences("docworkspace", Context.MODE_PRIVATE)
            .getString("relay_address", null)
            ?.takeIf { it.isNotBlank() }

    /**
     * Internal client for the engines' bulk passes. Routes are probed before
     * the pass chooses one client; after that the pass keeps that client so a
     * classified NOT_SENT stays a real not-sent. Probing first is what lets a
     * phone leaving Wi‑Fi reach the same pinned PC through its private route
     * without waiting for the next foreground connection timer.
     */
    suspend fun api(): HostApi? {
        val host = db.hostDao().first() ?: return null
        val token = secrets.token(host.id) ?: return null
        val routes = orderedRoutes(host)
        val selected = try {
            HostAddress.firstRouteConcurrent(routes) { route ->
                val health = HostApi(route, host.fingerprint, token, connectTimeoutMs = 2_500).health()
                if (health.hostId != host.id) {
                    throw IllegalStateException("That route answers with a different workspace identity")
                }
                health
            }
        } catch (error: Throwable) {
            if (HostAddress.isRouteMiss(error)) return null
            throw error
        }
        val (route, health) = selected
        workingRoute = route
        HostRouteStore.persistObservedRoutes(db, route, health)
        return HostApi(route, host.fingerprint, token)
    }

    /**
     * The address list for one request. [block] runs against the first route
     * that answers; a route that does not answer falls through to the next.
     */
    suspend fun <T> call(block: (HostApi) -> T): T = withRoute(block)

    /** Route-aware one-shot call that maps every failure through [guarded] rules. */
    private suspend fun <T> routed(label: String, block: (HostApi) -> T): Result<T> =
        withContext(Dispatchers.IO) { guarded(label) { withRoute(block) } }

    /**
     * Merges a fresh address list from the PC into the saved routes. The
     * answering route leads; hosts that report no list change nothing.
     */
    suspend fun learnRoutes(urls: List<String>) = withContext(Dispatchers.IO) {
        HostRouteLock.mutex.withLock {
            val host = db.hostDao().first() ?: return@withLock
            val primary = workingRoute ?: host.baseUrl
            val hidden = HostAddress.routeList(host.hiddenRoutes)
            val mergedRoutes = HostAddress.mergeObservedRouteList(
                primary,
                urls,
                HostAddress.routes(host.baseUrl, host.routes),
                hidden,
            )
            val merged = mergedRoutes.joinToString("|")
            if (merged != host.routes && merged.isNotBlank()) {
                db.hostDao().insert(host.copy(baseUrl = mergedRoutes.first(), routes = merged))
            }
        }
    }

    suspend fun host(): HostEntity? = db.hostDao().first()

    /**
     * Probes every saved route until the PC answers, and learns the address
     * list it reports. Returns the working health, or null when no route
     * answered. A wrong certificate stops the probe at once.
     */
    suspend fun health(): HealthDto? = withContext(Dispatchers.IO) {
        val host = db.hostDao().first() ?: return@withContext null
        val token = secrets.token(host.id)
        val direct = HostAddress.routes(host.baseUrl, host.routes)
        val relayRoute = relayLoopbackRoute(host)
        val routes = if (relayRoute != null && relayRoute !in direct) direct + relayRoute else direct
        val first = run {
            val lead = workingRoute
            if (lead != null && lead in routes) listOf(lead) + routes.filter { it != lead } else routes
        }
        val (route, health) = try {
            HostAddress.firstRouteConcurrent(first) { r -> clientFor(host, r, token.orEmpty()).health() }
        } catch (error: Throwable) {
            if (HostAddress.isRouteMiss(error)) null else throw error
        } ?: return@withContext null
        workingRoute = route
        if (route != host.baseUrl || health.urls.isNotEmpty()) {
            HostRouteStore.persistObservedRoutes(db, route, health)
        }
        health
    }

    /** A proof may be written only while that exact route is still a visible saved route. */
    private suspend fun recordRemoteAccessProofIfCurrent(hostId: String, route: String) {
        HostRouteLock.mutex.withLock {
            val current = db.hostDao().first() ?: return@withLock
            val visible = HostAddress.routes(current.baseUrl, current.routes)
            if (current.id == hostId && route in visible) {
                remoteAccess.record(hostId, route)
            }
        }
    }

    /**
     * Probes connectivity the way the product means it: TLS must match the
     * pinned certificate and an authenticated request must be accepted. Health
     * alone is not enough because it is deliberately unauthenticated; a revoked
     * phone would otherwise look "connected" while every real action failed.
     */
    suspend fun probeConnection(): ConnectionProbe = withContext(Dispatchers.IO) {
        val host = db.hostDao().first() ?: return@withContext ConnectionProbe.Unreachable(
            HostFailure(
                kind = FailureKind.NOT_PAIRED,
                title = "This phone is not paired",
                detail = "There is no trusted PC saved on this phone.",
                action = "Pair with your PC to open the workspace.",
                canRetry = false,
                needsPairing = true,
            ),
        )
        val token = secrets.token(host.id).orEmpty()
        val routes = orderedRoutes(host)
        var lastMiss: Throwable? = null
        // Health and roots are read-only, so they may race. The first
        // authenticated answer wins instead of waiting behind a dead LAN route;
        // losing probes cannot write or consume anything.
        val answered = try {
            HostAddress.firstRouteConcurrent(routes) { route ->
                try {
                    val client = HostApi(route, host.fingerprint, token, connectTimeoutMs = 2_500)
                    val health = client.health()
                    // Authenticate once per probe. This catches revocation and bad
                    // device credentials without turning every browse request into
                    // an extra round trip.
                    client.roots()
                    health
                } catch (error: Throwable) {
                    if (HostAddress.isRouteMiss(error)) throw error
                    throw RouteRefusal(route, error)
                }
            }
        } catch (error: Throwable) {
            if (error is RouteRefusal) {
                return@withContext ConnectionProbe.Refused(error.route, HostFailure.from(error.failure))
            }
            if (!HostAddress.isRouteMiss(error)) throw error
            lastMiss = error
            null
        }
        if (answered != null) {
            val (route, health) = answered
            workingRoute = route
            if (route != host.baseUrl || health.urls.isNotEmpty()) {
                HostRouteStore.persistObservedRoutes(db, route, health)
            }
            val routeMeta = HostAddress.decodeRouteMeta(host.routeMeta) + HostRouteStore.healthRouteMeta(health)
            if (HostAddress.routeKind(route, routeMeta[route]) == HostAddress.RouteKind.PRIVATE_OVERLAY) {
                recordRemoteAccessProofIfCurrent(host.id, route)
            }
            return@withContext ConnectionProbe.Online(route, health)
        }
        ConnectionProbe.Unreachable(
            HostFailure(
                kind = FailureKind.OFFLINE,
                title = "No route to your PC answered",
                detail = if (routes.size == 1) {
                    "The saved address did not answer. The PC may be asleep, DocWorkspace may be closed, or this phone may be on a different network."
                } else {
                    "None of the ${routes.size} saved addresses answered. The PC may be asleep, DocWorkspace may be closed, or none of its known networks are reachable from this phone."
                },
                action = "Wake the PC and open DocWorkspace. If you are away from home, use the private-network address shown on the PC.",
                canRetry = true,
            ).also { it.initCause(lastMiss) },
        )
    }

    /**
     * Finds the already-paired PC again on the local network after its address
     * changed. Returns true only when DNS-SD supplied the exact saved host id
     * and fingerprint; the caller still performs the pinned HTTPS probe before
     * the route may become active.
     */
    suspend fun rediscoverPairedHost(): Boolean = withContext(Dispatchers.IO) {
        val host = db.hostDao().first() ?: return@withContext false
        val found = HostDiscovery(appContext).discoverPairedHost(host.id, host.fingerprint)
            ?: return@withContext false
        val url = "https://${found.address}:${found.port}"
        val normalized = normalizeHostUrl(url) ?: return@withContext false
        if (normalized in HostAddress.routeList(host.hiddenRoutes)) return@withContext false
        // Verify the route before storing it. TXT metadata is public, so a
        // hostile service could copy it; only a host holding the pinned
        // certificate key may turn a discovery answer into a saved route.
        val token = secrets.token(host.id).orEmpty()
        try {
            HostApi(normalized, host.fingerprint, token, connectTimeoutMs = 2_500, readTimeoutMs = 2_500).health()
        } catch (_: Throwable) {
            return@withContext false
        }
        val saved = HostRouteLock.mutex.withLock {
            val current = db.hostDao().first() ?: return@withLock false
            if (normalized in HostAddress.routeList(current.hiddenRoutes)) {
                false
            } else {
                val merged = HostAddress.encodeRoutes(normalized, HostAddress.routes(current.baseUrl, current.routes))
                db.hostDao().insert(current.copy(baseUrl = normalized, routes = merged))
                true
            }
        }
        if (saved) workingRoute = normalized
        saved
    }

    /**
     * Adds or revalidates a route after proving what can be proved now. A route
     * that does not answer may still be saved intentionally — the phone may
     * simply not be on that network yet — but a certificate/identity refusal is
     * never saved. The pinned certificate remains the identity boundary.
     */
    suspend fun addHostRoute(raw: String): Result<RouteAddition> = withContext(Dispatchers.IO) {
        val host = db.hostDao().first()
            ?: return@withContext Result.failure(IllegalStateException("Pair with a PC first."))
        val normalized = normalizeHostUrl(raw)
            ?: return@withContext Result.failure(
                IllegalArgumentException(
                    "Use https://address:port, for example https://garv-pc.tailnet.ts.net:47821",
                ),
            )
        val verified = try {
            // Health is deliberately unauthenticated, but the pinned TLS
            // certificate plus the returned workspace id prove this is a route
            // to the same PC. Device authorization is checked by normal use.
            val health = HostApi(normalized, host.fingerprint, connectTimeoutMs = 2_500).health()
            if (health.hostId != host.id) {
                return@withContext Result.failure(
                    IllegalStateException("That address answers with a different workspace identity, so it was not saved."),
                )
            }
            true
        } catch (error: Throwable) {
            if (!HostAddress.isRouteMiss(error)) {
                return@withContext Result.failure(HostFailure.from(error))
            }
            false
        }
        HostRouteLock.mutex.withLock {
            val current = db.hostDao().first()
                ?: return@withLock Result.failure(IllegalStateException("Pair with a PC first."))
            val existing = HostAddress.routes(current.baseUrl, current.routes)
            val alreadySaved = normalized in existing
            val ordered = HostAddress.insertionOrder(existing, normalized, verified)
            val newBase = current.baseUrl
            val hidden = HostAddress.routeList(current.hiddenRoutes).filter { it != normalized }
            val manual = (HostAddress.routeList(current.manualRoutes) + normalized).distinct()
            db.hostDao().insert(
                current.copy(
                    baseUrl = newBase,
                    routes = ordered.joinToString("|"),
                    hiddenRoutes = hidden.joinToString("|"),
                    manualRoutes = manual.joinToString("|"),
                ),
            )
            Result.success(RouteAddition(normalized, verified, alreadySaved))
        }
    }

    /**
     * Checks one route without reordering or saving it. Success requires the
     * pinned certificate, the same workspace id and an authorized device token;
     * an unreachable route is a truthful negative result rather than an error.
     */
    suspend fun testHostRoute(raw: String): Result<RouteTest> = withContext(Dispatchers.IO) {
        val host = db.hostDao().first()
            ?: return@withContext Result.failure(IllegalStateException("Pair with a PC first."))
        val normalized = normalizeHostUrl(raw)
            ?: return@withContext Result.failure(IllegalArgumentException("Use https://address:port"))
        val routeMeta = HostAddress.decodeRouteMeta(host.routeMeta)
        val staticPrivateNetwork = HostAddress.routeKind(normalized, routeMeta[normalized]) == HostAddress.RouteKind.PRIVATE_OVERLAY
        val token = tokenForHost(host.id).orEmpty()
        try {
            val client = HostApi(normalized, host.fingerprint, token, connectTimeoutMs = 2_500, readTimeoutMs = 2_500)
            val health = client.health()
            if (health.hostId != host.id) {
                return@withContext Result.failure(
                    IllegalStateException("That address answers with a different workspace identity."),
                )
            }
            client.roots()
            val responseMeta = routeMeta + HostRouteStore.healthRouteMeta(health)
            val privateNetwork = HostAddress.routeKind(normalized, responseMeta[normalized]) == HostAddress.RouteKind.PRIVATE_OVERLAY
            if (privateNetwork) recordRemoteAccessProofIfCurrent(host.id, normalized)
            Result.success(RouteTest(normalized, verified = true, privateNetwork = privateNetwork, detail = null))
        } catch (error: Throwable) {
            if (HostAddress.isRouteMiss(error)) {
                Result.success(
                    RouteTest(
                        normalized,
                        verified = false,
                        privateNetwork = staticPrivateNetwork,
                        detail = "No answer arrived. The PC may be asleep, DocWorkspace may be closed, or this network cannot carry that route.",
                    ),
                )
            } else {
                Result.failure(HostFailure.from(error))
            }
        }
    }

    /** The latest proof that a private-network route reached this pinned PC. */
    suspend fun remoteAccessProof(): RemoteAccessProof? = withContext(Dispatchers.IO) {
        val host = db.hostDao().first() ?: return@withContext null
        remoteAccess.proof(host.id)
    }

    /**
     * Removes one fallback route. The last route cannot be removed because an
     * empty route list would make the paired PC impossible to find even though
     * its trusted identity remains on the phone.
     */
    suspend fun removeHostRoute(raw: String): Result<String> = withContext(Dispatchers.IO) {
        val normalized = normalizeHostUrl(raw)
            ?: return@withContext Result.failure(IllegalArgumentException("That is not a valid route."))
        HostRouteLock.mutex.withLock {
            val host = db.hostDao().first()
                ?: return@withContext Result.failure(IllegalStateException("Pair with a PC first."))
            val existing = HostAddress.routes(host.baseUrl, host.routes)
            if (normalized !in existing) {
                return@withContext Result.failure(IllegalStateException("That route is not saved."))
            }
            if (existing.size == 1) {
                return@withContext Result.failure(
                    IllegalStateException("Keep at least one address for this PC."),
                )
            }
            val remaining = existing.filter { it != normalized }
            val newBase = if (host.baseUrl == normalized) remaining.first() else host.baseUrl
            val meta = HostAddress.decodeRouteMeta(host.routeMeta) - normalized
            val hidden = (HostAddress.routeList(host.hiddenRoutes) + normalized).distinct()
            val manual = HostAddress.routeList(host.manualRoutes).filter { it != normalized }
            db.hostDao().insert(
                host.copy(
                    baseUrl = newBase,
                    routes = remaining.joinToString("|"),
                    routeMeta = HostAddress.encodeRouteMeta(meta),
                    hiddenRoutes = hidden.joinToString("|"),
                    manualRoutes = manual.joinToString("|"),
                ),
            )
            if (workingRoute == normalized) workingRoute = null
            if (remoteAccess.proof(host.id)?.route == normalized) remoteAccess.clear(host.id)
            Result.success(normalized)
        }
    }

    /** Parsing lives in [HostAddress] so it is testable without a database. */
    internal fun normalizeHostUrl(raw: String): String? = HostAddress.parse(raw)

    /**
     * Pairs through the first address that answers. QR payloads can carry every
     * interface the PC knows about, so the LAN address failing must not strand
     * pairing when the same pinned PC is reachable through a private network.
     * A certificate/access/protocol answer is never treated as a route miss.
     */
    suspend fun pair(
        baseUrl: String,
        code: String,
        fingerprint: String,
        candidateRoutes: List<String> = emptyList(),
        routeInterfaces: Map<String, String> = emptyMap(),
        approvedCertificateChange: PinnedCertificateChange? = null,
        relayAddress: String? = null,
    ): Result<HostEntity> =
        withContext(Dispatchers.IO) {
            var routeCount = 0
            var routeSelected = false
            runCatching {
                // The PC prints the fingerprint in groups and some keyboards add
                // spacing or newlines, so keep only hex digits before checking.
                val normalizedFingerprint = fingerprint
                    .filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
                    .lowercase()
                require(normalizedFingerprint.length == 64) {
                    "The fingerprint must be the 64-character code shown on the PC"
                }
                val requested = if (candidateRoutes.isEmpty()) listOf(baseUrl) else candidateRoutes
                val routes = requested.mapNotNull(HostAddress::parse).distinct()
                require(routes.isNotEmpty()) { "The address must be an https:// address" }
                routeCount = routes.size

                fun probe(url: String): Pair<HostApi, HealthDto> {
                    val client = HostApi(url, normalizedFingerprint, connectTimeoutMs = 3_000)
                    val health = client.health()
                    require(health.protoVersion == PROTO_VERSION) {
                        "PC speaks protocol ${health.protoVersion}; this app needs $PROTO_VERSION"
                    }
                    return client to health
                }

                // Select the route with an unauthenticated health probe first.
                // The one-time pairing code is then sent exactly once: a network
                // failure after that point must never be retried on another
                // route as if the first PC could not have consumed it.
                val (url, probed) = HostAddress.firstRouteConcurrent(routes) { probe(it) }
                routeSelected = true
                val (client, health) = probed
                val previous = db.hostDao().first()
                // Check the unauthenticated workspace identity before spending
                // the one-time code. A wrong PC or changed certificate must fail
                // here, not after the valid code has been consumed.
                validatePairingIdentity(previous, health.hostId, normalizedFingerprint, approvedCertificateChange)
                val response = try {
                    client.pair(
                        code = code.filter { it.isDigit() }.take(6),
                        deviceId = secrets.deviceId(),
                        deviceName = deviceName(),
                    )
                } catch (error: ApiException) {
                    throw IllegalStateException(pairingMessage(errorCode(error.body)))
                }
                if (!response.ok || response.token.isNullOrBlank()) {
                    throw IllegalStateException(pairingMessage(response.error))
                }
                val hostId = response.hostId ?: health.hostId
                validatePairingIdentity(previous, hostId, normalizedFingerprint, approvedCertificateChange)
                val visibleRoutes = previous?.let { HostAddress.routes(it.baseUrl, it.routes) } ?: emptyList()
                val hiddenRoutes = previous?.let { HostAddress.routeList(it.hiddenRoutes) } ?: emptyList()
                val mergedRoutes = if (previous == null) {
                    // Health normally reports the same interfaces again. Keep
                    // QR candidates too: an interface can disappear from the
                    // host list without making the pinned route foreign.
                    HostAddress.encodeRoutes(url, health.urls + routes)
                } else {
                    HostAddress.mergeObservedRoutes(
                        primary = url,
                        reported = health.urls + routes,
                        existing = visibleRoutes,
                        hidden = hiddenRoutes,
                    )
                }
                val mergedRouteMeta = HostAddress.encodeRouteMeta(
                    (previous?.let { HostAddress.decodeRouteMeta(it.routeMeta) } ?: emptyMap()) +
                        routeInterfaces +
                        HostRouteStore.healthRouteMeta(health),
                )
                val host = HostEntity(
                    id = hostId,
                    name = response.hostName ?: health.hostName,
                    baseUrl = url,
                    routes = mergedRoutes,
                    routeMeta = mergedRouteMeta,
                    hiddenRoutes = previous?.hiddenRoutes ?: "",
                    manualRoutes = previous?.manualRoutes ?: "",
                    fingerprint = normalizedFingerprint,
                    pairedAt = System.currentTimeMillis(),
                )
                // REPLACE is atomic for the same host id. Clearing first would
                // leave a crash window with no pairing even though every local
                // copy and draft was deliberately preserved.
                db.hostDao().insert(host)
                secrets.saveToken(host.id, response.token)
                // The relay hint rides pairing so nobody types it by hand. It is
                // transport, never identity — the pinned certificate decides.
                if (!relayAddress.isNullOrBlank()) {
                    appContext.getSharedPreferences("docworkspace", Context.MODE_PRIVATE)
                        .edit()
                        .putString("relay_address", relayAddress.trim())
                        .apply()
                }
                host
            }.recoverCatching { error ->
                // Pairing failures already carry a friendly explanation in some
                // paths; make sure transport errors get one too, so the screen
                // never shows a bare socket message.
                throw if (routeCount > 1 && !routeSelected && HostAddress.isRouteMiss(error)) {
                    HostFailure(
                        kind = FailureKind.OFFLINE,
                        title = "None of the PC addresses answered",
                        detail = "The phone tried $routeCount addresses from the pairing code. The PC may be asleep, DocWorkspace may be closed, or the private network may not be connected on both devices.",
                        action = "Wake the PC and check the private network on both devices, then scan a new code.",
                        canRetry = true,
                    )
                } else {
                    when (error) {
                        is IllegalStateException -> HostFailure(
                            kind = FailureKind.ACCESS,
                            title = "Pairing did not complete",
                            detail = error.message ?: "The PC did not accept this pairing attempt.",
                            action = "Generate a new code on the PC, then try again.",
                            canRetry = true,
                            needsPairing = true,
                        )
                        else -> HostFailure.from(error)
                    }
                }
            }
        }

    /**
     * Writes every piece of local work with user value into
     * filesDir/rescued/<timestamp>/ before unpair wipes it. Structure mirrors
     * the workspace paths so the rescue reads as the workspace did. A
     * manifest records what was carried and why. Best-effort by design: a
     * failed rescue must never block the privacy boundary itself.
     */
    private suspend fun rescueBeforeWipe() {
        val drafts = db.draftDao().all()
        val outbox = db.outboxDao().all()
        val cached = db.cacheDao().all()
        if (drafts.isEmpty() && cached.isEmpty()) return

        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val rootDir = File(appContext.filesDir, "rescued/$stamp")
        val pathsByFileId = cached.associate { it.fileId to it.relPath }
        val carried = mutableListOf<String>()

        // Queued operations are the most committed form of unsent work.
        outbox.forEach { op ->
            if (op.content.isNotEmpty()) {
                val rel = pathsByFileId[op.fileId] ?: op.fileId
                val target = File(rootDir, com.docworkspace.app.core.RescuePlan.unsentName(rel))
                target.parentFile?.mkdirs()
                target.writeText(op.content)
                carried.add("unsent edit: $rel")
            }
        }

        // Drafts not already captured by the outbox.
        val outboxFileIds = outbox.map { it.fileId }.toSet()
        drafts.forEach { draft ->
            if (draft.fileId in outboxFileIds) return@forEach
            if (!com.docworkspace.app.core.RescuePlan.draftHasUnsentWork(draft.content)) return@forEach
            val rel = pathsByFileId[draft.fileId] ?: draft.fileId
            val target = File(rootDir, com.docworkspace.app.core.RescuePlan.unsentName(rel))
            target.parentFile?.mkdirs()
            target.writeText(draft.content)
            carried.add("unsent draft: $rel")
        }

        // Offline copies the person chose to keep.
        cached.filter { it.pinned }.forEach { entry ->
            val source = File(entry.localPath)
            if (!source.exists()) return@forEach
            val target = File(rootDir, com.docworkspace.app.core.RescuePlan.safeRelative(entry.relPath, entry.name))
            target.parentFile?.mkdirs()
            runCatching { source.copyTo(target, overwrite = true) }
                .onSuccess { carried.add("kept copy: ${entry.relPath}") }
        }

        if (carried.isNotEmpty()) {
            rootDir.mkdirs()
            File(rootDir, "manifest.txt").writeText(
                buildString {
                    appendLine("Rescued before unpairing on ")
                    appendLine(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date()))
                    appendLine()
                    appendLine("These are copies of work that was on this phone when the PC")
                    appendLine("connection was removed. Nothing here syncs anywhere; it is yours")
                    appendLine("to use or delete.")
                    appendLine()
                    carried.forEach { appendLine("- $it") }
                },
            )
        } else {
            rootDir.deleteRecursively()
        }
    }

    /** Rescue folders waiting on this phone, newest first. */
    fun rescueFolders(): List<File> {
        val parent = File(appContext.filesDir, "rescued")
        return parent.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name } ?: emptyList()
    }

    suspend fun unpair() = withContext(Dispatchers.IO) {
        val host = db.hostDao().first()
        // The boundary is a privacy boundary — everything document-derived
        // leaves — but bytes the person wrote or deliberately kept are not
        // the PC's to take. Before anything is wiped, the rescue carries
        // unsent edits, queued work and offline copies into app-private
        // storage that survives unpairing, with a manifest the recovery
        // surface can read. Reinstalling Windows must not mean losing the
        // phone side of the work.
        runCatching { rescueBeforeWipe() }
        if (host != null) {
            db.hostDao().clear()
            db.shareDao().clear()
            secrets.clearToken(host.id)
            remoteAccess.clear(host.id)
        }
        db.cacheDao().all().forEach {
            files.delete(File(it.localPath))
            db.cacheDao().delete(it.fileId)
            db.offlineTextDao().delete(it.fileId)
            db.offlineTextDao().deleteIndexState(it.fileId)
        }
        db.draftDao().all().forEach {
            files.deleteJournal(it.fileId)
            db.draftDao().delete(it.fileId)
        }
        db.outboxDao().all().forEach { db.outboxDao().delete(it.opId) }
        db.incomingShareDao().clear()
        db.conflictDao().open().forEach { db.conflictDao().resolve(it.id, System.currentTimeMillis()) }
        // Cache and journal cleanup above misses copies made by "Keep both",
        // abandoned .part files, and derived image thumbnails. Unpair is a
        // privacy boundary: remove all document-derived local representation.
        files.clearAll()
        File(appContext.cacheDir, "thumbs").deleteRecursively()
        ThumbnailMemory.clear()
        com.docworkspace.app.net.HostApiClientFactory.evictConnections()
    }

    suspend fun roots(): Result<List<RootDto>> {
        val result = routed("GET /v1/roots") { client -> client.roots() }
        result.onSuccess { roots ->
            val now = System.currentTimeMillis()
            db.withTransaction {
                db.shareDao().clear()
                db.shareDao().upsertAll(
                    roots.map {
                        ShareEntity(
                            rootId = it.rootId,
                            name = it.name,
                            kind = it.kind,
                            accessMode = it.accessMode,
                            paused = it.paused,
                            missing = it.missing,
                            updatedAt = now,
                        )
                    },
                )
            }
        }
        return result
    }

    /** Current host-wide automatic-backup evidence, without absolute PC paths. */
    suspend fun backupState(): Result<com.docworkspace.app.net.BackupStateDto> = withContext(Dispatchers.IO) {
        try {
            Result.success(withRoute { client -> client.backupState() })
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is ApiException && error.code == 404) {
                Result.failure(
                    HostFailure(
                        kind = FailureKind.SERVER,
                        title = "Update the PC to see backup state",
                        detail = "This PC answers files and sync, but it does not know the backup-state request yet.",
                        action = "Update DocWorkspace on the PC, then check again.",
                        canRetry = false,
                    ),
                )
            } else {
                Result.failure(HostFailure.from(error))
            }
        }
    }

    /** Ask the PC to start its already-configured backup; completion arrives through later state reads. */
    suspend fun runBackupNow(): Result<com.docworkspace.app.net.BackupStateDto> = withContext(Dispatchers.IO) {
        try {
            Result.success(withRoute { client -> client.runBackupNow() })
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is ApiException && error.code == 400 && error.body.contains("BACKUP_NOT_READY")) {
                Result.failure(
                    HostFailure(
                        kind = FailureKind.ACCESS,
                        title = "Backup did not start",
                        detail = "The PC says automatic backups are paused, missing a folder, or already running.",
                        action = "Check the backup settings on the PC, or refresh the state here.",
                        canRetry = true,
                    ),
                )
            } else if (error is ApiException && error.code == 403 && error.body.contains("READ_ONLY")) {
                Result.failure(
                    HostFailure(
                        kind = FailureKind.ACCESS,
                        title = "This phone cannot start backups",
                        detail = "The PC allows this phone to read files, but not to start backup work.",
                        action = "Start the backup on the PC, or use a device allowed to edit the workspace.",
                        canRetry = false,
                    ),
                )
            } else {
                Result.failure(HostFailure.from(error))
            }
        }
    }

    /** Pause or resume future automatic backups on the PC. */
    suspend fun setBackupEnabled(enabled: Boolean): Result<com.docworkspace.app.net.BackupStateDto> = withContext(Dispatchers.IO) {
        try {
            Result.success(withRoute { client -> client.setBackupEnabled(enabled) })
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is ApiException && error.code == 403 && error.body.contains("READ_ONLY")) {
                Result.failure(
                    HostFailure(
                        kind = FailureKind.ACCESS,
                        title = "This phone cannot change backups",
                        detail = "The PC allows this phone to read files, but not to change backup settings.",
                        action = "Change backup settings on the PC, or use a device allowed to edit the workspace.",
                        canRetry = false,
                    ),
                )
            } else {
                Result.failure(HostFailure.from(error))
            }
        }
    }

    /** Last share metadata the PC confirmed; used only to preserve offline intent. */
    suspend fun cachedShares(): List<RootDto> = withContext(Dispatchers.IO) {
        db.shareDao().all().map {
            RootDto(
                rootId = it.rootId,
                name = it.name,
                kind = it.kind,
                accessMode = it.accessMode,
                paused = it.paused,
                missing = it.missing,
            )
        }
    }

    /**
     * A live row freshly returned by the PC is newer evidence than a cached
     * tombstone. Clearing only that boolean preserves the verified local bytes
     * and lets sync reconcile revision/content normally; it never deletes or
     * overwrites drafts/outbox state.
     */
    internal suspend fun reconcileLiveCacheEntries(fileIds: Collection<String>) = withContext(Dispatchers.IO) {
        val wanted = fileIds.toSet()
        if (wanted.isEmpty()) return@withContext
        db.withTransaction {
            db.cacheDao().all()
                .filter { it.fileId in wanted && it.hostDeleted }
                .forEach { db.cacheDao().upsert(it.copy(hostDeleted = false)) }
        }
    }

    suspend fun tree(
        rootId: String,
        dir: String,
        after: String? = null,
        limit: Int? = null,
    ): Result<TreeResponse> = withContext(Dispatchers.IO) {
        guarded("GET /v1/tree") {
            val response = withRoute { client -> client.tree(rootId, dir, after = after, limit = limit) }
            if (response.error != null) throw HostFailure(
                kind = FailureKind.ACCESS,
                title = "The PC could not open this folder",
                detail = "The PC reported: ${response.error}. Nothing was changed.",
                action = "Go back up a folder, or refresh the listing.",
                canRetry = true,
            )
            reconcileLiveCacheEntries(response.entries.filter { !it.missing }.mapNotNull { it.fileId })
            response
        }
    }

    /** Recursive server-side metadata count for one folder; no document bytes are transferred. */
    suspend fun folderStats(rootId: String, dir: String): Result<FolderStatsDto> = withContext(Dispatchers.IO) {
        guarded("GET /v1/folder-stats") {
            withRoute { client -> client.folderStats(rootId, dir) }
        }
    }

    /** Small host-confirmed freshness fingerprint for one share. */
    suspend fun indexState(rootId: String): Result<IndexStateDto> = withContext(Dispatchers.IO) {
        guarded("GET /v1/index-state") {
            withRoute { client -> client.indexState(rootId) }
        }
    }

    /**
     * Foreground long-poll on the currently trusted route. The wait is bounded
     * by the host, while the client timeout leaves room for TLS/network latency.
     * Null means the route could not answer; fallback rediscovery belongs to the
     * authenticated connection probe rather than a tour of stale addresses.
     */
    suspend fun liveIndexState(rootId: String, since: String, waitMs: Long): IndexStateDto? = withContext(Dispatchers.IO) {
        val host = db.hostDao().first() ?: return@withContext null
        val token = secrets.token(host.id) ?: return@withContext null
        val route = workingRoute ?: host.baseUrl
        try {
            HostApi(
                route,
                host.fingerprint,
                token,
                connectTimeoutMs = 1_500,
                readTimeoutMs = waitMs + 4_000,
            ).indexState(rootId, since = since, waitMs = waitMs)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Flat inventory used only when the person explicitly searches a whole
     * share. The server may cap it; callers must surface `truncated` rather
     * than implying the search covered every document.
     */
    suspend fun shareFiles(rootId: String, dir: String = ""): Result<AllFilesResponse> =
        withContext(Dispatchers.IO) {
            guarded("GET /v1/files") {
                val response = withRoute { client -> client.allFilesComplete(rootId, dir) }
                reconcileLiveCacheEntries(response.files.filter { !it.missing }.mapNotNull { it.fileId })
                response
            }
        }

    suspend fun searchShare(rootId: String, query: String): Result<com.docworkspace.app.net.SearchResponse> =
        withContext(Dispatchers.IO) {
            guarded("POST /v1/search") {
                val response = withRoute { client -> client.searchShare(rootId, query) }
                reconcileLiveCacheEntries(response.results.mapNotNull { it.fileId })
                response
            }
        }

    /**
     * Runs one call to the PC and turns every failure into a [HostFailure] so
     * the UI can explain what really happened instead of showing a parser or
     * socket exception.
     */
    private inline fun <T> guarded(label: String, block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val failure = HostFailure.from(error)
        android.util.Log.w("DocWorkspace", "$label failed: ${error.javaClass.simpleName}: ${error.message}")
        Result.failure(failure)
    }

    suspend fun cached(fileId: String): CacheEntry? = db.cacheDao().find(fileId)

    /** Confirmed resumable replacement bytes by file, for rows that otherwise only say “Saving…”. */
    suspend fun replacementUploadProgress(): Map<String, Float> = withContext(Dispatchers.IO) {
        db.outboxDao().all()
            .filter {
                it.kind == "replace_content" &&
                    it.payloadBytes > 0 &&
                    it.payloadSentBytes > 0 &&
                    it.state in setOf("QUEUED", "SYNCING", "UNKNOWN", "ACKNOWLEDGED")
            }
            .associate {
                val fraction = (it.payloadSentBytes.toFloat() / it.payloadBytes.toFloat()).coerceIn(0f, 1f)
                // Every byte may be uploaded while the PC is still hashing and
                // applying it. Do not let transport progress visually claim completion.
                it.fileId to if (fraction >= 1f) 0.99f else fraction
            }
    }

    /**
     * Recently changed documents as the PC knows them, newest first. This is
     * what makes Home alive before anything has been opened on the phone:
     * empty continuation is a fact about the phone, not about the workspace.
     * Returns null when no route answers — the caller degrades quietly.
     */
    suspend fun pcRecents(limit: Int = 8): List<com.docworkspace.app.net.RecentFileDto>? =
        withContext(Dispatchers.IO) {
            runCatching { withRoute { api -> api.recentFiles(limit) }.files }
                .getOrNull()
        }

    /** Documents opened most recently, for the Home continuation list. */
    suspend fun recentDocuments(limit: Int = 6): List<CacheEntry> =
        withContext(Dispatchers.IO) {
            if (limit <= 0) return@withContext emptyList()
            // Home needs only a handful of rows. Read a small SQL-ordered window
            // first, then widen it only when missing/deleted rows were filtered
            // out; correctness is preserved without decoding a huge cache on
            // every cold start.
            var fetch = maxOf(limit, limit * 4)
            while (true) {
                val batch = db.cacheDao().recent(fetch)
                val usable = batch
                    .filter { !it.hostDeleted && completeLocalCopy(it) }
                    .take(limit)
                if (usable.size == limit || batch.size < fetch) return@withContext usable
                val total = db.cacheDao().count()
                if (fetch >= total) return@withContext usable
                fetch = minOf(fetch.toLong() * 4, total.toLong()).toInt()
            }
            error("recentDocuments expansion always returns")
        }

    /** Bytes that are present with the byte count recorded for that copy. */
    private fun completeLocalCopy(path: String, size: Long): Boolean {
        // One metadata probe carries both type and size. Checking length alone
        // would wrongly accept a directory whose directory-entry size happens
        // to match the document length.
        val attrs = runCatching {
            NioFiles.readAttributes(File(path).toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        }.getOrNull() ?: return false
        return attrs.isRegularFile && (size < 0 || attrs.size() == size)
    }

    private fun completeLocalCopy(entry: CacheEntry): Boolean = completeLocalCopy(entry.localPath, entry.size)

    suspend fun stateFor(fileId: String, hostDeleted: Boolean = false): DocState {
        val entry = db.cacheDao().find(fileId)
        val draft = db.draftDao().find(fileId)
        val outbox = db.outboxDao().activeFor(fileId)
        val conflict = db.conflictDao().openFor(fileId)
        val externallyChanged = db.externalEditDao().find(fileId)?.state == ExternalEditPolicy.STATE_CHANGED
        return resolveState(entry, draft, outbox, conflict != null, externallyChanged, hostDeleted, syncPaused())
    }

    data class StateSnapshot(
        val states: Map<String, DocState>,
        /** Protected copies whose bytes are complete; independent of sync state. */
        val offlinePrepared: Set<String>,
    )

    /**
     * State for a whole folder in four queries, not four per file. Browse used
     * to call [stateFor] for every row: a 1,000-file folder meant 4,000 Room
     * round trips before the list could settle. The four tables are small, and
     * one pass over each is cheaper than thousands of indexed lookups.
     */
    suspend fun stateSnapshotFor(
        fileIds: Collection<String>,
        localFilePresence: ((CacheEntry) -> Boolean?)? = null,
        entryEvidence: List<CacheEntry>? = null,
    ): StateSnapshot = withContext(Dispatchers.IO) {
        val wanted = fileIds.toSet()
        if (wanted.isEmpty()) return@withContext StateSnapshot(emptyMap(), emptySet())
        val sourceEntries = entryEvidence ?: db.cacheDao().findByIds(wanted)
        val entries = sourceEntries.filter { it.fileId in wanted }.associateBy { it.fileId }
        val active = setOf("QUEUED", "SYNCING", "UNKNOWN", "ACKNOWLEDGED")
        coroutineScope {
            val draftsDeferred = async { db.draftDao().all() }
            val outboxDeferred = async { db.outboxDao().all() }
            val conflictsDeferred = async { db.conflictDao().open() }
            val externalEditsDeferred = async { db.externalEditDao().all() }
            val pausedDeferred = async { syncPaused() }
            val drafts = draftsDeferred.await().filter { it.fileId in wanted }.associateBy { it.fileId }
            val outbox = outboxDeferred.await()
                .filter { it.fileId in wanted && it.state in active }
                .groupBy { it.fileId }
                .mapValues { (_, rows) -> rows.maxByOrNull { it.createdAt } }
            val conflicts = conflictsDeferred.await().filter { it.fileId in wanted }.map { it.fileId }.toSet()
            val externallyChanged = externalEditsDeferred.await()
                .filter { it.fileId in wanted && it.state == ExternalEditPolicy.STATE_CHANGED }
                .map { it.fileId }
                .toSet()
            val paused = pausedDeferred.await()
            val presentById = entries.mapValues { (_, entry) ->
                // Presence alone is not availability: a truncated or partially
                // overwritten protected copy must be repaired, not advertised
                // as offline ready. Callers that batch a filesystem scan may
                // supply the same completeness decision without repeating it.
                localFilePresence?.invoke(entry) ?: completeLocalCopy(entry)
            }
            val states = wanted.associateWith { id ->
                resolveState(
                    entries[id],
                    drafts[id],
                    outbox[id],
                    id in conflicts,
                    id in externallyChanged,
                    false,
                    paused,
                    entries[id]?.let { presentById[id] },
                )
            }
            val offlinePrepared = entries.values
                .filter { it.pinned && !it.hostDeleted && presentById[it.fileId] == true }
                .map { it.fileId }
                .toSet()
            StateSnapshot(states, offlinePrepared)
        }
    }

    suspend fun statesFor(
        fileIds: Collection<String>,
        localFilePresence: ((CacheEntry) -> Boolean?)? = null,
        entryEvidence: List<CacheEntry>? = null,
    ): Map<String, DocState> = stateSnapshotFor(fileIds, localFilePresence, entryEvidence).states

    private fun resolveState(
        entry: CacheEntry?,
        draft: DraftEntity?,
        outbox: OutboxEntity?,
        hasOpenConflict: Boolean,
        externallyChanged: Boolean,
        hostDeleted: Boolean,
        paused: Boolean,
        localFilePresent: Boolean? = null,
    ): DocState {
        val hasCompleteLocalContent = entry != null && (localFilePresent ?: completeLocalCopy(entry))
        val signals = DocSignals(
            hasLocalContent = hasCompleteLocalContent,
            offlinePrepared = entry?.pinned == true && hasCompleteLocalContent,
            hasUnsyncedDraft = (draft != null || externallyChanged) && outbox == null,
            hostAcknowledged = entry?.acknowledged == true && draft == null && outbox == null,
            outbox = outbox?.state?.let {
                when (it) {
                    "QUEUED" -> OutboxState.QUEUED
                    "SYNCING" -> OutboxState.SYNCING
                    "ACKNOWLEDGED" -> OutboxState.ACKNOWLEDGED
                    "UNKNOWN" -> OutboxState.UNKNOWN
                    "FAILED" -> OutboxState.FAILED
                    else -> null
                }
            },
            attempts = outbox?.attempts ?: 0,
            hasOpenConflict = hasOpenConflict,
            hostDeleted = hostDeleted || entry?.hostDeleted == true,
            syncPaused = paused,
        )
        return DocumentStateResolver.resolve(signals)
    }

    /**
     * Reads the PC side of a conflict for preview only. The bytes go to a
     * temporary file and are deleted; they never replace the cached copy,
     * the phone's draft, or the conflicted local version before the person
     * chooses what continues.
     */
    suspend fun hostTextPreview(fileId: String, maxBytes: Long = 256 * 1024): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                withRoute { client ->
                    val meta = client.meta(fileId)
                    if (meta.size > maxBytes) {
                        throw IllegalStateException("The PC copy is too large to preview here")
                    }
                    val staging = java.io.File.createTempFile("conflict-preview-", ".part", files.cacheDir)
                    try {
                        client.downloadTo(fileId, staging, expectedSize = 0, onProgress = { _, _ -> })
                        if (staging.length() > maxBytes) {
                            throw IllegalStateException("The PC copy changed while it was being previewed")
                        }
                        String(staging.readBytes(), Charsets.UTF_8)
                    } finally {
                        staging.delete()
                    }
                }
            }.recoverCatching { error ->
                throw com.docworkspace.app.net.HostFailure.from(error)
            }
        }

    /** Pinned documents only; no directory walk and no full cache scan. */
    suspend fun pinnedEntries(): List<CacheEntry> = withContext(Dispatchers.IO) {
        db.cacheDao().pinned().filter { completeLocalCopy(it) }
    }

    /**
     * Every verified copy currently usable without the PC. Unpinned cache is
     * less durable than a pinned copy, but while the bytes are present it is
     * honest to offer them; the interface labels that difference explicitly.
     */
    suspend fun availableCachedEntries(): List<CacheEntry> = withContext(Dispatchers.IO) {
        db.cacheDao().all().filter { !it.hostDeleted && completeLocalCopy(it) }
    }

    suspend fun pinnedCount(): Int = withContext(Dispatchers.IO) { db.cacheDao().pinnedCount() }

    /** Reactive offline-ready count: database changes trigger the scan, but only complete bytes count. */
    fun pinnedCountFlow(): Flow<Int> = db.cacheDao().observePinnedCount().map {
        // The filesystem scan belongs off the collector thread. Home collects
        // this flow on the main scope; checking thousands of protected copies
        // there would freeze startup just to produce one number.
        withContext(Dispatchers.IO) {
            db.cacheDao().pinnedCopyLocations().count { copy -> completeLocalCopy(copy.localPath, copy.size) }
        }
    }

    data class PrepareResult(val success: Boolean, val message: String?, val pinned: Boolean)

    /**
     * Protect bytes already verified on this phone without contacting the PC.
     * This is a local move from volatile cache into protected offline storage;
     * it is not a claim that the PC still has the same revision.
     */
    suspend fun pinCached(fileId: String): PrepareResult = withContext(Dispatchers.IO) {
        val entry = db.cacheDao().find(fileId)
            ?: return@withContext PrepareResult(false, "No verified copy is on this phone", false)
        val source = File(entry.localPath)
        if (!source.isFile) {
            return@withContext PrepareResult(false, "The copy on this phone is missing", false)
        }
        if (entry.size >= 0 && source.length() != entry.size) {
            return@withContext PrepareResult(false, "The copy on this phone is incomplete", false)
        }
        if (entry.pinned) return@withContext PrepareResult(true, null, true)
        val target = files.offlineFile(fileId, entry.name)
        try {
            val sameLocation = source.absolutePath == target.absolutePath
            val finalPath = if (sameLocation) {
                source.absolutePath
            } else {
                val temp = files.tempFor(target)
                try {
                    files.copySynced(source, temp)
                    files.promote(temp, target)
                } catch (copyError: Exception) {
                    files.deleteTempAndProgress(temp)
                    throw copyError
                }
                target.absolutePath
            }
            db.cacheDao().upsert(
                entry.copy(
                    localPath = finalPath,
                    pinned = true,
                    pinReason = "OFFLINE",
                    lastAccess = System.currentTimeMillis(),
                ),
            )
            // Only retire the volatile copy after Room points at the protected
            // one. If the database write fails, the original path still opens.
            if (!sameLocation) files.delete(source)
            PrepareResult(true, null, true)
        } catch (_: Exception) {
            PrepareResult(false, "The copy could not be protected on this phone", false)
        }
    }

    /** Returns an already materialized derived preview without contacting the PC. */
    suspend fun existingThumbnailFile(fileId: String, rev: Long, edge: Int = ThumbnailCache.ROW_EDGE): File? = withContext(Dispatchers.IO) {
        if (fileId.isBlank() || rev <= 0) return@withContext null
        val target = File(File(appContext.cacheDir, "thumbs"), ThumbnailCache.fileName(fileId, rev, edge))
        if (target.isFile && target.length() > 0) {
            target.setLastModified(System.currentTimeMillis())
            target
        } else {
            null
        }
    }

    /**
     * Returns the revision/edge-scoped cached JPEG preview file, fetching it
     * from the PC when necessary. A null answer is deliberately non-fatal: rows
     * fall back to the file-type icon and viewers may fall back to authoritative
     * bytes. Derived previews are never the original document.
     */
    suspend fun thumbnailFile(fileId: String, rev: Long, edge: Int = ThumbnailCache.ROW_EDGE): File? = withContext(Dispatchers.IO) {
        if (fileId.isBlank() || rev <= 0) return@withContext null
        val dir = File(appContext.cacheDir, "thumbs")
        dir.mkdirs()
        val target = File(dir, ThumbnailCache.fileName(fileId, rev, edge))
        if (target.isFile && target.length() > 0) {
            target.setLastModified(System.currentTimeMillis())
            return@withContext target
        }
        thumbnailPermits.acquire()
        try {
            // Another row may have completed the same preview while this one waited.
            if (target.isFile && target.length() > 0) {
                target.setLastModified(System.currentTimeMillis())
                return@withContext target
            }
            val negativeKey = "$fileId:$rev:$edge"
            val now = System.currentTimeMillis()
            val negativeUntil = synchronized(thumbnailNoPreview) { thumbnailNoPreview[negativeKey] ?: 0L }
            if (negativeUntil > now) return@withContext null
            val tmp = File(dir, target.name + "." + java.util.UUID.randomUUID().toString() + ".tmp")
            tmp.delete()
            var transportFailed = false
            val fetched = try {
                withRoute { client -> client.thumbnailTo(fileId, rev, tmp, edge) }
            } catch (_: Throwable) {
                transportFailed = true
                null
            }
            if (fetched == null || tmp.length() <= 0) {
                tmp.delete()
                // Unsupported/undecodable sources do not change minute to minute.
                // Network failures are not recorded here: they throw instead of
                // producing a null, so reconnection can still earn a preview.
                if (!transportFailed) {
                    synchronized(thumbnailNoPreview) {
                        thumbnailNoPreview[negativeKey] = System.currentTimeMillis() + 5 * 60_000
                    }
                }
                return@withContext null
            }
            synchronized(thumbnailNoPreview) { thumbnailNoPreview.remove(negativeKey) }
            target.delete()
            val moved = try {
                java.nio.file.Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
                true
            } catch (_: Exception) {
                try {
                    java.nio.file.Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                } catch (_: Exception) {
                    false
                }
            }
            tmp.delete()
            if (!moved) return@withContext null
            target.setLastModified(System.currentTimeMillis())
            ThumbnailCache.prune(dir)
            target
        } finally {
            thumbnailPermits.release()
        }
    }

    /** Downloads a document. [pin] keeps it for offline use and protects it from eviction. */
    suspend fun download(
        fileId: String,
        rootId: String,
        relPath: String,
        name: String,
        expectedSize: Long,
        pin: Boolean,
        onProgress: ((Float) -> Unit)? = null,
    ): PrepareResult = withContext(Dispatchers.IO) {
        var temp: File? = null
        val existing = db.cacheDao().find(fileId)
        val size = if (expectedSize > 0) expectedSize else existing?.size ?: 0
        try {
            val check = StoragePolicy.canPrepare(
                fileSize = size,
                usedBytes = files.usedBytes(),
                quotaBytes = secrets.storageQuotaBytes,
                freeDiskBytes = files.freeBytes(),
            )
            if (!check.allowed) return@withContext PrepareResult(false, check.reason, false)
            val target = if (pin) files.offlineFile(fileId, name) else files.cacheFile(fileId, name)
            // Download into a sibling temp file: the verified copy in place is
            // untouched until the transfer passes every check.
            val staging = files.tempFor(target)
            temp = staging
            // A copy the phone already holds is most of the bytes. When the
            // file is large enough for the checksum exchange to be worth it,
            // ask the PC for only the blocks that differ; the answer is
            // promoted only after its SHA-256 matches exactly, and anything
            // less than that proof silently means the ordinary whole download.
            val priorFile = existing?.localPath?.let { java.io.File(it) }
            val deltaResult = if (existing != null && priorFile != null && priorFile.exists() &&
                size >= com.docworkspace.app.core.DeltaSync.MIN_BYTES &&
                size <= com.docworkspace.app.core.DeltaSync.MAX_BYTES &&
                existing.size > 0 && existing.size == priorFile.length()
            ) {
                val attempt = try {
                    withRoute { client ->
                        client.deltaDownload(fileId, priorFile, existing.size, staging)
                    }
                } catch (_: Exception) {
                    null
                }
                if (attempt != null) onProgress?.invoke(1f)
                attempt
            } else {
                null
            }
            val download = deltaResult ?: withRoute { client ->
                client.downloadTo(fileId, staging, expectedSize = size) { written, total ->
                    if (total > 0) onProgress?.invoke((written.toFloat() / total).coerceIn(0f, 1f))
                }
            }
            if (download.size == 0L && size > 0) {
                return@withContext PrepareResult(false, "The PC sent an empty file — nothing was replaced", false)
            }
            if (expectedSize > 0 && download.size != expectedSize) {
                return@withContext PrepareResult(
                    false,
                    "The file changed on the PC while downloading — try again",
                    false,
                )
            }
            files.promote(staging, target)
            temp = null
            val entry = (existing ?: CacheEntry(
                fileId = fileId,
                hostId = db.hostDao().first()?.id ?: "",
                rootId = rootId,
                relPath = relPath,
                name = name,
                size = download.size,
                rev = download.rev,
                contentHash = download.contentHash,
                localSha256 = download.sha256,
                localPath = target.absolutePath,
                cachedAt = System.currentTimeMillis(),
                lastAccess = System.currentTimeMillis(),
                pinned = pin,
                pinReason = if (pin) "OFFLINE" else null,
            )).copy(
                size = download.size,
                rev = download.rev,
                contentHash = download.contentHash,
                localSha256 = download.sha256,
                localPath = target.absolutePath,
                cachedAt = System.currentTimeMillis(),
                lastAccess = System.currentTimeMillis(),
                pinned = pin || existing?.pinned == true,
                pinReason = if (pin || existing?.pinned == true) "OFFLINE" else null,
                acknowledged = false,
                hostDeleted = false,
            )
            db.cacheDao().upsert(entry)
            // The download just proved the PC is right there: indexing the
            // extracted text now costs one small lookup and keeps offline
            // content search current for interactive copies. Mirror batches do
            // not pass through here; the bounded sync backfill indexes those.
            indexCopyText(fileId)
            // Retire the superseded copy only after Room points at the verified
            // target. If the database write fails, the previous path still opens.
            if (existing != null && existing.localPath != target.absolutePath) {
                files.delete(File(existing.localPath))
            }
            PrepareResult(true, null, entry.pinned)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (error is ApiException && (error.code == 404 || error.code == 410)) {
                temp?.let { files.deleteTempAndProgress(it) }
                temp = null
            }
            val failure = HostFailure.from(error)
            PrepareResult(false, "${failure.title}. ${failure.action}", false)
        } finally {
            // Small failed transfers are removed. Large ones keep their .part file
            // plus progress marker: those bytes were fsynced, are visible in
            // Storage, and unconfirmed bytes are truncated before resume.
            temp?.let {
                if (size <= HostApi.WHOLE_RESPONSE_MAX_BYTES) files.deleteTempAndProgress(it)
            }
        }
    }

    /** Returns false when protection cannot be removed without risking unsent work or local bytes. */
    suspend fun unpin(fileId: String): Boolean = withContext(Dispatchers.IO) {
        val entry = db.cacheDao().find(fileId) ?: return@withContext false
        if (db.draftDao().find(fileId) != null) return@withContext false
        val current = File(entry.localPath)
        if (!current.isFile) return@withContext false
        val cacheTarget = files.cacheFile(fileId, entry.name)
        try {
            val sameLocation = current.absolutePath == cacheTarget.absolutePath
            if (!sameLocation) {
                val temp = files.tempFor(cacheTarget)
                try {
                    files.copySynced(current, temp)
                    files.promote(temp, cacheTarget)
                } catch (copyError: Exception) {
                    files.deleteTempAndProgress(temp)
                    throw copyError
                }
            }
            db.cacheDao().upsert(
                entry.copy(pinned = false, pinReason = null, localPath = cacheTarget.absolutePath, acknowledged = false),
            )
            // Room now points at the cache copy; only then retire the protected copy.
            if (!sameLocation) files.delete(current)
            true
        } catch (_: Exception) {
            false
        }
    }

    data class DocSnapshot(
        val fileId: String,
        val name: String,
        val content: String?,
        val baseRev: Long,
        val state: DocState,
        val editable: Boolean,
        /** True when the content came from a local unsent draft. */
        val hasDraft: Boolean,
    )

    suspend fun openDocument(fileId: String, name: String, editable: Boolean): DocSnapshot =
        withContext(Dispatchers.IO) {
            db.cacheDao().touch(fileId, System.currentTimeMillis())
            val draft = db.draftDao().find(fileId)
            val entry = db.cacheDao().find(fileId)
            val content = draft?.content
                ?: entry?.let { files.readText(File(it.localPath)) }
            DocSnapshot(
                fileId = fileId,
                name = entry?.name ?: name,
                content = content,
                baseRev = draft?.baseRev ?: entry?.rev ?: 0,
                state = stateFor(fileId),
                editable = editable,
                hasDraft = draft != null,
            )
        }

    /** Journal-first save: bytes hit disk (fsync) before the DB row says they exist. */
    suspend fun saveDraft(
        fileId: String,
        baseRev: Long,
        content: String,
        version: Long = nextDraftVersion(),
    ) = withContext(Dispatchers.IO) {
        draftLock.withLock { writeDraftLocked(fileId, baseRev, content, version) }
    }

    private suspend fun writeDraftLocked(
        fileId: String,
        baseRev: Long,
        content: String,
        version: Long,
    ): Boolean {
        val latest = lastDraftVersion[fileId] ?: Long.MIN_VALUE
        if (version < latest) return false
        lastDraftVersion[fileId] = version
        // Text that already equals the copy the PC confirmed is not pending
        // work. Writing it left a draft behind after a successful send, so
        // Offline showed an unsent edit that did not exist.
        val contentBytes = content.toByteArray(Charsets.UTF_8)
        val confirmed = db.cacheDao().find(fileId)
        if (confirmed != null && confirmed.acknowledged && confirmed.localPath.isNotBlank() &&
            confirmed.size == contentBytes.size.toLong()
        ) {
            val stored = runCatching { File(confirmed.localPath).readBytes() }.getOrNull()
            if (stored != null && stored.contentEquals(contentBytes)) {
                if (db.draftDao().find(fileId) != null) {
                    db.draftDao().delete(fileId)
                    files.deleteJournal(fileId)
                }
                return false
            }
        }
        // The caller's remembered revision can be older than the cache after a
        // quiet autosync commits in the background. Use the newer cache revision
        // only when this phone's own reconciled commit proves that the open
        // editor really was based on it. If the cache advanced any other way,
        // the caller's older base is essential divergence evidence and must
        // produce a conflict rather than silently rebase text the person never
        // saw. Once a draft exists its base is already that evidence.
        val existingDraft = db.draftDao().find(fileId)
        val effectiveBaseRev = when {
            existingDraft != null -> existingDraft.baseRev
            confirmed != null && LocalCommitTracker.current(fileId) == confirmed.rev -> confirmed.rev
            else -> baseRev
        }
        val meta = files.journalMetaFile(fileId)
        val recordedBaseRev = runCatching { meta.readText().trim().toLongOrNull() }.getOrNull()
        if (recordedBaseRev != effectiveBaseRev) {
            files.writeAtomicSynced(meta, effectiveBaseRev.toString())
        }
        files.writeAtomicSynced(files.journalFile(fileId), contentBytes)
        db.draftDao().upsert(
            DraftEntity(
                fileId = fileId,
                baseRev = effectiveBaseRev,
                content = content,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        return true
    }

    suspend fun draft(fileId: String): DraftEntity? = withContext(Dispatchers.IO) {
        db.draftDao().find(fileId)
    }

    suspend fun discardDraft(fileId: String) = withContext(Dispatchers.IO) {
        draftLock.withLock {
            // Block a stale autosave that was already in flight from recreating
            // the draft immediately after the person discarded it.
            lastDraftVersion[fileId] = nextDraftVersion()
            files.deleteJournal(fileId)
            db.draftDao().delete(fileId)
        }
    }

    /**
     * A crash between the fsynced journal file and the Room row would leave an
     * edit that exists only as a file. The journal is written first by design,
     * so rebuild the row from the file — never the other way round.
     */
    suspend fun recoverOrphanDrafts(): Int = withContext(Dispatchers.IO) {
        var recovered = 0
        val journals = files.journalDir.listFiles() ?: return@withContext 0
        for (file in journals) {
            if (!file.isFile || file.length() > 2_000_000L) continue
            val name = file.name
            if (!name.endsWith(".md")) continue
            val fileId = name.dropLast(3)
            val meta = files.journalMetaFile(fileId)
            // An empty document is a real edit, but a zero-length file alone is
            // indistinguishable from an abandoned partial write. The metadata
            // written before the journal is what makes the empty draft safe to recover.
            if (file.length() == 0L && !meta.isFile) continue
            if (db.draftDao().find(fileId) != null) continue
            val cache = db.cacheDao().find(fileId)
            val baseRev = runCatching { meta.readText().trim().toLongOrNull() }.getOrNull()
                ?: cache?.rev ?: 0
            db.draftDao().upsert(
                DraftEntity(
                    fileId = fileId,
                    baseRev = baseRev,
                    content = file.readText(),
                    updatedAt = file.lastModified(),
                ),
            )
            recovered++
        }
        // Metadata without journal bytes cannot represent an edit. Removing it
        // here is cleanup only; the document-bearing file is never touched.
        for (meta in journals) {
            if (!meta.isFile || !meta.name.endsWith(".meta")) continue
            val fileId = meta.name.dropLast(5)
            if (!files.journalFile(fileId).isFile) files.delete(meta)
        }
        recovered
    }

    private fun syncPaused(): Boolean =
        appContext.getSharedPreferences("docworkspace", Context.MODE_PRIVATE)
            .getBoolean("sync_paused", false)

    /**
     * Queues the current durable draft and syncs it as automatic work. Manual
     * sends use [saveDraftAndQueue] with force; this path must respect retry
     * backoff so offline typing cannot burn the bounded attempt budget.
     */
    suspend fun queueAndSync(fileId: String): SyncEngine.Report = withContext(Dispatchers.IO) {
        val queued = draftLock.withLock { enqueueDraftLocked(fileId) }
        if (!queued) SyncEngine.Report(0, 0, 0, 0, "Nothing to sync")
        else engine.syncPending()
    }

    /**
     * Saves the exact bytes the editor sent and queues those bytes under one
     * lock. An autosave arriving during the network round trip writes a newer
     * draft for the next send instead of changing the operation already queued.
     */
    suspend fun saveDraftAndQueue(
        fileId: String,
        baseRev: Long,
        content: String,
        version: Long = nextDraftVersion(),
    ): SyncEngine.Report = withContext(Dispatchers.IO) {
        val queued = draftLock.withLock {
            writeDraftLocked(fileId, baseRev, content, version)
            enqueueDraftLocked(fileId)
        }
        if (!queued) SyncEngine.Report(0, 0, 0, 0, "Nothing to sync")
        else engine.syncPending(force = true)
    }

    private suspend fun enqueueDraftLocked(fileId: String): Boolean {
        val draft = db.draftDao().find(fileId) ?: return false
        val active = db.outboxDao().activeFor(fileId)
        if (active == null) {
            db.outboxDao().upsert(
                OutboxEntity(
                    opId = UUID.randomUUID().toString(),
                    fileId = fileId,
                    baseRev = draft.baseRev,
                    content = draft.content,
                    hostHash = null,
                    state = "QUEUED",
                    attempts = 0,
                    lastError = null,
                    createdAt = System.currentTimeMillis(),
                ),
            )
        }
        return true
    }

    /** Push queued edits, then pull PC-side changes for every cached file. */
    suspend fun syncNow(force: Boolean = false): SyncEngine.Report = withContext(Dispatchers.IO) {
        try {
            val report = engine.syncAll(force)
            // Files created on the PC have to reach a share the person asked to
            // keep. The batch is bounded per run, so the first sync of a large
            // share cannot hold the radio for minutes.
            val arrived = try {
                mirror.keepUp()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0
            }
            if (arrived > 0) report.copy(pulled = report.pulled + arrived) else report
        } catch (error: Exception) {
            SyncEngine.Report(0, 0, 0, 1, error.message ?: "Sync could not complete")
        }
    }

    // ----- Keeping a whole share on this phone -------------------------------

    /** What it would take to keep the share: how many files, how many bytes. */
    suspend fun planShare(rootId: String, dirPath: String): Result<MirrorEngine.Plan> =
        withContext(Dispatchers.IO) { mirror.plan(rootId, dirPath) }

    suspend fun syncShare(rootId: String, rootName: String, dirPath: String, mode: String): MirrorEngine.Report {
        val work = mirrorWorkScope.async {
            try {
                mirror.start(rootId, rootName, dirPath, mode)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                MirrorEngine.Report(0, 0, 1, 0, MirrorEngine.STATE_PAUSED, error.message ?: "Could not read this share")
            }
        }
        // Await is cancellation-sensitive for the caller, but the work itself is
        // not: closing Browse must not silently abandon a durable copy request.
        // WorkManager is the watchdog for the harsher case where Android kills
        // the whole process before the application-scoped transfer finishes.
        SyncWorker.requestMirrorNow(appContext)
        return work.await()
    }

    suspend fun mirrorJob(rootId: String, dirPath: String): MirrorEntity? =
        withContext(Dispatchers.IO) { mirror.job(rootId, dirPath) }

    suspend fun mirrorJobs(): List<MirrorEntity> = withContext(Dispatchers.IO) { mirror.jobs() }

    suspend fun pauseShare(rootId: String, dirPath: String) =
        withContext(Dispatchers.IO) { mirror.pause(rootId, dirPath) }

    suspend fun cancelShare(rootId: String, dirPath: String) =
        withContext(Dispatchers.IO) { mirror.cancel(rootId, dirPath) }

    suspend fun forgetShare(rootId: String, dirPath: String) =
        withContext(Dispatchers.IO) { mirror.forget(rootId, dirPath) }

    suspend fun resumeShare(rootId: String, dirPath: String): MirrorEngine.Report {
        val work = mirrorWorkScope.async {
            try {
                mirror.resume(rootId, dirPath)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                MirrorEngine.Report(0, 0, 1, 0, MirrorEngine.STATE_PAUSED, error.message ?: "Could not resume")
            }
        }
        SyncWorker.requestMirrorNow(appContext)
        return work.await()
    }

    suspend fun recoverableDeleted(rootId: String): Result<List<RecoverableDeleteDto>> =
        routed("GET /v1/recovery/deleted") { client -> client.deletedRecovery(rootId).deleted }

    suspend fun versions(fileId: String): Result<com.docworkspace.app.net.VersionsResponse> =
        routed("GET /v1/file/versions") { client -> client.versions(fileId) }

    /** Extracted search text for an in-app Office preview. Presentation data
     * only — the verified original remains the authoritative download. */
    suspend fun textPreview(fileId: String): Result<com.docworkspace.app.net.TextPreviewDto> {
        val result = routed("GET /v1/file/text-preview") { client -> client.textPreview(fileId) }
        result.onSuccess { preview ->
            // The text was fetched anyway; if a copy lives on this phone, the
            // offline content index can keep it without another request.
            if (db.cacheDao().find(fileId) != null && preview.text.isNotEmpty()) {
                db.offlineTextDao().replace(fileId, preview.text.take(OFFLINE_TEXT_INDEX_MAX_CHARS))
            }
        }
        return result
    }

    /** Largest amount of extracted text indexed per copy. Search evidence does
     * not need the tail of a huge document, and an unbounded index would grow
     * without serving anyone. */
    private val OFFLINE_TEXT_INDEX_MAX_CHARS = 200_000

    /**
     * Indexes one copy's extracted text for offline content search. Best
     * effort: a failure leaves the copy unindexed, which search treats as
     * "no evidence", never as an error. Only presentation text is stored.
     */
    suspend fun indexCopyText(fileId: String): Boolean = withContext(Dispatchers.IO) {
        val entry = db.cacheDao().find(fileId) ?: return@withContext false
        val result = try {
            withRoute { client -> client.textPreview(fileId) }
        } catch (_: Exception) {
            return@withContext false
        }
        db.offlineTextDao().replace(fileId, result.text.take(OFFLINE_TEXT_INDEX_MAX_CHARS))
        // The hash makes the row honest: when the copy's bytes move on, this
        // evidence is stale and the next sync pass rebuilds it.
        db.offlineTextDao().upsertIndexState(
            com.docworkspace.app.data.OfflineTextIndexStateEntity(fileId, entry.contentHash),
        )
        true
    }

    data class OfflineContentHit(val fileId: String, val snippet: String)

    /** Copies present but not yet reflected in the text index. Search absence is only proven when this is zero. */
    suspend fun unindexedCopyCount(): Int = withContext(Dispatchers.IO) {
        try {
            val states = db.offlineTextDao().indexStates().associate { it.fileId to it.contentHash }
            db.cacheDao().all().count { states[it.fileId] != it.contentHash }
        } catch (_: Exception) {
            0
        }
    }

    /** Copies on this phone whose indexed text matches the query words. */
    suspend fun searchOfflineContent(query: String): List<OfflineContentHit> = withContext(Dispatchers.IO) {
        val match = com.docworkspace.app.core.OfflineSearch.ftsMatch(query) ?: return@withContext emptyList()
        try {
            db.offlineTextDao().search(match).map {
                // Document text is full of line breaks and structure marks;
                // a snippet reads as one flowing line.
                // Structure section markers (control byte 0x01) live inside
                // extraction text; they are bytes, not words. They become a
                // space — dropping them would glue the words they separate.
                val clean = it.snippet
                    .map { ch -> if (ch.isISOControl()) ' ' else ch }
                    .joinToString("")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                OfflineContentHit(it.fileId, clean)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }



    private fun CacheEntry.asSearchEntry(snippet: String?, matchKind: String) = com.docworkspace.app.net.EntryDto(
        fileId = fileId,
        name = name,
        relPath = relPath,
        kind = "file",
        size = size,
        rev = rev,
        contentHash = contentHash,
        mtime = cachedAt,
        editable = true,
        capability = com.docworkspace.app.core.Capabilities.forName(name),
        mime = "",
        missing = hostDeleted,
        snippet = snippet,
        matchKind = matchKind,
    )

    /**
     * What the phone itself can answer for a share-wide search while the PC is
     * away: content matches inside this share's copies plus name/path matches
     * across them. This is partial evidence — copies only, never the share —
     * and the interface must say so rather than present it as the PC's answer.
     * Content matches lead because they are the evidence no other surface has.
     */
    suspend fun offlineCopySearch(rootId: String, query: String): List<com.docworkspace.app.net.EntryDto> = withContext(Dispatchers.IO) {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return@withContext emptyList()
        try {
            val copies = db.cacheDao().forRoot(rootId)
            if (copies.isEmpty()) return@withContext emptyList()
            val contentHits = searchOfflineContent(query).associateBy { it.fileId }
            val seen = mutableSetOf<String>()
            val out = mutableListOf<com.docworkspace.app.net.EntryDto>()
            copies.forEach { copy ->
                val hit = contentHits[copy.fileId] ?: return@forEach
                out += copy.asSearchEntry(hit.snippet, "content")
                seen += copy.fileId
            }
            copies.forEach { copy ->
                if (copy.fileId in seen) return@forEach
                val haystack = "${copy.name} ${copy.relPath}".lowercase()
                if (terms.all { haystack.contains(it) }) {
                    out += copy.asSearchEntry(null, "name")
                }
            }
            out.take(50)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun archiveListing(fileId: String): Result<com.docworkspace.app.net.ArchiveListingDto> =
        routed("GET /v1/file/archive") { client -> client.archiveListing(fileId) }

    suspend fun archiveEntryText(fileId: String, path: String): Result<com.docworkspace.app.net.ArchiveEntryTextDto> =
        routed("POST /v1/file/archive-entry") { client -> client.archiveEntryText(fileId, path) }

    suspend fun versionContent(versionId: String): Result<VersionContentDto> =
        routed("GET /v1/version") { client -> client.versionContent(versionId) }


    suspend fun recoverableFolders(rootId: String): Result<List<FolderDeletionDto>> =
        routed("GET /v1/recovery/folders") { client -> client.folderRecovery(rootId).folders }

    suspend fun restoreFolderRecovery(deletionId: String, opId: String): Result<OpResult> =
        routed("POST /v1/recovery/folders/restore") { client -> client.restoreFolderRecovery(deletionId, opId) }

    suspend fun purgeFolderRecovery(deletionId: String): Result<PurgeRecoveryResponse> =
        routed("DELETE /v1/recovery/folders") { client -> client.purgeFolderRecovery(deletionId) }

    suspend fun purgeDeletedRecovery(fileId: String): Result<PurgeRecoveryResponse> =
        routed("DELETE /v1/recovery/deleted") { client -> client.purgeDeletedRecovery(fileId) }

    /**
     * Restores through the PC's verified snapshot path. A successful restore is
     * a new PC revision, so the local copy is pulled forward before the caller
     * refreshes its listing.
     */
    suspend fun restoreVersion(fileId: String, versionId: String, opId: String): Result<OpResult> =
        withContext(Dispatchers.IO) {
            guarded("POST /v1/version/restore") {
                val response = withRoute { client -> client.restoreVersion(versionId, opId) }
                val outcome = response.outcome
                    ?: throw java.io.IOException(response.detail ?: "The PC did not report a restore result")
                if (outcome.status == "APPLIED") {
                    refreshDocument(fileId)
                }
                outcome
            }
        }

    /**
     * Checks one cached document against the PC and copies new bytes down when
     * the PC revision moved on. Returns true when the local copy changed.
     */
    enum class DocumentRefresh { UPDATED, UNCHANGED, UNAVAILABLE }

    suspend fun refreshDocumentDetailed(fileId: String, foregroundLive: Boolean = false): DocumentRefresh = withContext(Dispatchers.IO) {
        val host = db.hostDao().first() ?: return@withContext DocumentRefresh.UNAVAILABLE
        try {
            val client = if (foregroundLive) {
                // Foreground liveness must be cheap. It uses only the route
                // currently believed to work and a short timeout; route touring
                // and rediscovery belong to the controller's authenticated probe.
                val token = secrets.token(host.id) ?: return@withContext DocumentRefresh.UNAVAILABLE
                val route = workingRoute ?: host.baseUrl
                HostApi(route, host.fingerprint, token, connectTimeoutMs = 1_500, readTimeoutMs = 3_000)
            } else {
                withRoute { it }
            }
            val outcome = engine.refreshDocumentOutcome(client, fileId)
            if (outcome == com.docworkspace.app.sync.SyncEngine.Refresh.UPDATED) {
                db.cacheDao().find(fileId)?.let {
                    db.cacheDao().touch(fileId, System.currentTimeMillis())
                }
            }
            when (outcome) {
                com.docworkspace.app.sync.SyncEngine.Refresh.UPDATED -> DocumentRefresh.UPDATED
                com.docworkspace.app.sync.SyncEngine.Refresh.FAILED -> DocumentRefresh.UNAVAILABLE
                else -> DocumentRefresh.UNCHANGED
            }
        } catch (_: Exception) {
            DocumentRefresh.UNAVAILABLE
        }
    }

    suspend fun refreshDocument(fileId: String): Boolean =
        refreshDocumentDetailed(fileId) == DocumentRefresh.UPDATED

    data class ImportFailure(val name: String, val reason: String)
    data class ImportReport(val queued: Int, val failed: List<ImportFailure>)

    private data class ImportSource(val uri: Uri, val name: String, val sizeBytes: Long?)

    private data class CopiedImport(val bytes: Long, val sha256: String)

    private fun importSource(uri: Uri): ImportSource {
        var name: String? = null
        var size: Long? = null
        runCatching {
            appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        }
        val fallback = Uri.decode(uri.lastPathSegment.orEmpty()).substringAfterLast('/')
        return ImportSource(uri, (name ?: fallback).ifBlank { "imported-file" }, size)
    }

    /**
     * Copies a content URI before any queue row exists. The source document is
     * allowed to disappear afterward; the outbox must never point back at it.
     */
    private fun copyImportPayload(uri: Uri, target: File, preserveExistingTarget: Boolean = false): CopiedImport {
        val input = appContext.contentResolver.openInputStream(uri)
            ?: throw IOException("Android would not open the selected file")
        val temp = files.tempFor(target)
        temp.delete()
        var total = 0L
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            input.use { source ->
                FileOutputStream(temp).use { out ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        total += read
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            files.promote(temp, target)
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            return CopiedImport(total, sha256)
        } catch (error: Throwable) {
            temp.delete()
            if (!preserveExistingTarget) target.delete()
            throw error
        }
    }

    /**
     * Removes payload bytes whose outbox row was never written because the
     * process died between copy and queue. App startup calls this before any
     * new import can begin; the import lock covers later calls.
     */
    suspend fun cleanupOrphanImportPayloads() = withContext(Dispatchers.IO) {
        val referenced = (
            db.outboxDao().all().map { it.payloadPath } +
                db.incomingShareDao().all().map { it.payloadPath }
            )
            .filter { it.isNotBlank() }
            .toSet()
        files.payloadDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".part") || file.absolutePath !in referenced) file.delete()
        }
    }

    private fun sha256Bytes(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Uri(uri: Uri): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = runCatching { appContext.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return null
        input.use { source ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = runCatching { source.read(buffer) }.getOrElse { return null }
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    data class IncomingSharePrepareReport(
        val batchId: String,
        val prepared: Int,
        val failed: List<ImportFailure>,
        val alreadyHandled: Boolean = false,
    )

    data class IncomingShareQueueReport(
        val queued: Int,
        val kept: List<ImportFailure>,
    )

    private fun stableUuid(value: String): String =
        UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString()


    /**
     * Android may redeliver the original share intent after rotation or process
     * death. The outbox row that once proved consumption is deliberately deleted
     * after the PC acknowledges it, so consumption needs its own small durable
     * record. It stores only opaque batch ids and timestamps, never file names.
     */
    private fun markIncomingShareHandled(batchId: String) {
        val now = System.currentTimeMillis()
        val cutoff = now - 30L * 24L * 60L * 60L * 1000L
        val keep = shareIntakePrefs.all.entries.mapNotNull { entry ->
            val at = entry.value as? Long ?: return@mapNotNull null
            if (at >= cutoff) entry.key to at else null
        }.takeLast(500).toMap()
        shareIntakePrefs.edit().apply {
            clear()
            keep.forEach { (key, at) -> putLong(key, at) }
            putLong(batchId, now)
        }.apply()
    }

    fun incomingShareAlreadyHandled(batchId: String): Boolean =
        shareIntakePrefs.contains(batchId)

    /**
     * Copies bytes out of Android's temporary share permission immediately.
     * First delivery uses deterministic ids so recreation with the same intent
     * reuses the same durable batch. Explicitly receiving an already handled
     * share again deliberately creates fresh operation ids; otherwise the PC
     * would correctly treat the repeated op id as the same operation.
     */
    suspend fun prepareIncomingShares(uris: List<Uri>, allowHandled: Boolean = false): IncomingSharePrepareReport = importLock.withLock {
        cleanupOrphanImportPayloads()
        withContext(Dispatchers.IO) {
            val sources = uris.map(::importSource)
            val keyText = sources.joinToString("\n") { "${it.uri}|${it.name}|${it.sizeBytes ?: -1L}" }
            val intentionalCopyKey = if (allowHandled) "|again|${UUID.randomUUID()}" else ""
            val batchId = stableUuid("docworkspace-share-batch|$keyText$intentionalCopyKey")
            if (!allowHandled && incomingShareAlreadyHandled(batchId)) {
                return@withContext IncomingSharePrepareReport(
                    batchId = batchId,
                    prepared = 0,
                    failed = emptyList(),
                    alreadyHandled = true,
                )
            }
            val duplicates = ImportPlan.duplicateNames(sources.map { it.name })
            val failures = mutableListOf<ImportFailure>()
            var prepared = 0
            var reservedBytes = 0L
            val usedAtBatchStart = files.usedBytes()
            val createdAt = System.currentTimeMillis()

            sources.forEachIndexed { position, source ->
                val key = source.name.lowercase()
                val opId = stableUuid("docworkspace-share-file|$batchId|$position|$key")
                val existingOutbox = db.outboxDao().find(opId)
                if (existingOutbox != null) return@forEachIndexed
                val existingIncoming = db.incomingShareDao().find(opId)
                val existingPayload = existingIncoming?.let { File(it.payloadPath) }
                if (
                    existingIncoming != null && existingPayload != null &&
                    existingPayload.isFile && existingPayload.length() == existingIncoming.sizeBytes &&
                    sha256File(existingPayload).equals(existingIncoming.sha256, ignoreCase = true) &&
                    sha256Uri(source.uri).equals(existingIncoming.sha256, ignoreCase = true)
                ) {
                    prepared++
                    return@forEachIndexed
                }
                when {
                    key in duplicates -> failures += ImportFailure(
                        source.name,
                        "Another shared file has the same Windows name.",
                    )
                    else -> {
                        val problem = ImportPlan.problemFor(source.name, source.sizeBytes)
                        if (problem != null) {
                            failures += ImportFailure(source.name, problem)
                            return@forEachIndexed
                        }
                        val usedBefore = usedAtBatchStart + reservedBytes
                        val declaredSize = source.sizeBytes
                        if (declaredSize != null) {
                            val storageCheck = StoragePolicy.canPrepare(
                                declaredSize,
                                usedBefore,
                                secrets.storageQuotaBytes,
                                files.freeBytes(),
                            )
                            if (!storageCheck.allowed) {
                                failures += ImportFailure(
                                    source.name,
                                    storageCheck.reason ?: "Not enough space in your storage limit.",
                                )
                                return@forEachIndexed
                            }
                        }
                        val target = files.payloadFile(opId)
                        try {
                            val copied = copyImportPayload(source.uri, target, preserveExistingTarget = existingIncoming != null)
                            val storageCheck = StoragePolicy.canPrepare(
                                copied.bytes,
                                usedBefore,
                                secrets.storageQuotaBytes,
                                files.freeBytes() + copied.bytes,
                            )
                            if (!storageCheck.allowed) {
                                throw IOException(storageCheck.reason ?: "Not enough space in your storage limit.")
                            }
                            db.incomingShareDao().upsertAll(
                                listOf(
                                    IncomingShareEntity(
                                        opId = opId,
                                        batchId = batchId,
                                        name = source.name,
                                        sizeBytes = copied.bytes,
                                        sha256 = copied.sha256,
                                        payloadPath = target.absolutePath,
                                        createdAt = createdAt,
                                        position = position,
                                    ),
                                ),
                            )
                            prepared++
                            reservedBytes += copied.bytes
                        } catch (error: Exception) {
                            if (existingIncoming == null) target.delete()
                            failures += ImportFailure(
                                source.name,
                                error.message ?: "Android could not copy this shared file into DocWorkspace.",
                            )
                        }
                    }
                }
            }
            IncomingSharePrepareReport(batchId, prepared, failures)
        }
    }

    suspend fun incomingShares(): List<IncomingShareEntity> = withContext(Dispatchers.IO) {
        db.incomingShareDao().all()
    }

    /**
     * Turns staged shared bytes into normal durable create operations. The same
     * payload file changes ownership atomically at the database level: either
     * the incoming row and no outbox row remain, or the outbox owns it.
     */
    suspend fun queueIncomingShareBatch(
        batchId: String,
        rootId: String,
        dirPath: String,
    ): IncomingShareQueueReport = importLock.withLock {
        withContext(Dispatchers.IO) {
            val rows = db.incomingShareDao().batch(batchId)
            if (rows.isEmpty()) return@withContext IncomingShareQueueReport(0, emptyList())
            val activePending = db.outboxDao().creates()
                .filter {
                    it.rootId == rootId &&
                        it.dirPath == dirPath.trim('/') &&
                        it.kind == "create_file" &&
                        it.state != "FAILED"
                }
                .map { it.fileName.lowercase() }
                .toSet()
            val duplicates = ImportPlan.duplicateNames(rows.map { it.name })
            val failures = mutableListOf<ImportFailure>()
            val validated = mutableListOf<IncomingShareEntity>()
            for (row in rows) {
                val key = row.name.lowercase()
                when {
                    key in duplicates -> failures += ImportFailure(
                        row.name,
                        "Another shared file has the same Windows name.",
                    )
                    key in activePending -> failures += ImportFailure(
                        row.name,
                        "A file with that name is already waiting to be created here.",
                    )
                    else -> {
                        val payload = File(row.payloadPath)
                        val valid = payload.isFile &&
                            payload.length() == row.sizeBytes &&
                            sha256File(payload).equals(row.sha256, ignoreCase = true)
                        if (!valid) {
                            failures += ImportFailure(
                                row.name,
                                "The private copy changed before it was queued. Discard it and share the file again.",
                            )
                        } else {
                            validated += row
                        }
                    }
                }
            }
            db.withTransaction {
                validated.forEach { row ->
                    db.outboxDao().upsert(
                        OutboxEntity(
                            opId = row.opId,
                            fileId = UUID.randomUUID().toString(),
                            baseRev = 0,
                            content = "",
                            hostHash = null,
                            state = "QUEUED",
                            attempts = 0,
                            lastError = null,
                            createdAt = System.currentTimeMillis(),
                            kind = "create_file",
                            rootId = rootId,
                            dirPath = dirPath.trim('/'),
                            fileName = row.name,
                            payloadPath = row.payloadPath,
                            payloadBytes = row.sizeBytes,
                            payloadSha256 = row.sha256,
                        ),
                    )
                    db.incomingShareDao().delete(row.opId)
                }
            }
            markIncomingShareHandled(batchId)
            IncomingShareQueueReport(validated.size, failures)
        }
    }

    /** Explicit user choice: staged shared bytes are removed before any PC operation exists. */
    suspend fun discardIncomingShareBatch(batchId: String): Int = importLock.withLock {
        withContext(Dispatchers.IO) {
            val rows = db.incomingShareDao().batch(batchId)
            db.incomingShareDao().deleteBatch(batchId)
            rows.forEach { File(it.payloadPath).delete() }
            markIncomingShareHandled(batchId)
            rows.size
        }
    }

    /**
     * Copies then queues real phone files as binary-safe create operations.
     * Copying happens before the row is written, so a process death can never
     * leave a queued import whose only bytes lived in another app's document.
     */
    suspend fun queueImportFiles(
        rootId: String,
        dirPath: String,
        uris: List<Uri>,
    ): ImportReport = importLock.withLock {
        cleanupOrphanImportPayloads()
        withContext(Dispatchers.IO) {
            val failures = mutableListOf<ImportFailure>()
            val sources = uris.map(::importSource)
            val duplicates = ImportPlan.duplicateNames(sources.map { it.name })
            val activePending = db.outboxDao().creates()
                .filter {
                    it.rootId == rootId &&
                        it.dirPath == dirPath.trim('/') &&
                        it.kind == "create_file" &&
                        it.state != "FAILED"
                }
                .map { it.fileName.lowercase() }
                .toSet()
            var queued = 0
            var reservedBytes = 0L
            val usedAtBatchStart = files.usedBytes()

            for (source in sources) {
                val key = source.name.lowercase()
                when {
                    key in duplicates -> failures += ImportFailure(
                        source.name,
                        "Another selected file has the same Windows name.",
                    )
                    key in activePending -> failures += ImportFailure(
                        source.name,
                        "A file with that name is already waiting to be created here.",
                    )
                    else -> {
                        val problem = ImportPlan.problemFor(source.name, source.sizeBytes)
                        if (problem != null) {
                            failures += ImportFailure(source.name, problem)
                            continue
                        }
                        val usedBefore = usedAtBatchStart + reservedBytes
                        val declaredSize = source.sizeBytes
                        if (declaredSize != null) {
                            val storageCheck = StoragePolicy.canPrepare(
                                declaredSize,
                                usedBefore,
                                secrets.storageQuotaBytes,
                                files.freeBytes(),
                            )
                            if (!storageCheck.allowed) {
                                failures += ImportFailure(
                                    source.name,
                                    storageCheck.reason ?: "Not enough space in your storage limit.",
                                )
                                continue
                            }
                        }
                        val opId = UUID.randomUUID().toString()
                        val target = files.payloadFile(opId)
                        try {
                            val copied = copyImportPayload(source.uri, target)
                            val copiedBytes = copied.bytes
                            val storageCheck = StoragePolicy.canPrepare(
                                copiedBytes,
                                usedBefore,
                                secrets.storageQuotaBytes,
                                // The copied payload is already on disk in temp form;
                                // add it back to evaluate the space before the copy began.
                                files.freeBytes() + copiedBytes,
                            )
                            if (!storageCheck.allowed) {
                                throw IOException(storageCheck.reason ?: "Not enough space in your storage limit.")
                            }
                            db.outboxDao().upsert(
                                OutboxEntity(
                                    opId = opId,
                                    fileId = UUID.randomUUID().toString(),
                                    baseRev = 0,
                                    content = "",
                                    hostHash = null,
                                    state = "QUEUED",
                                    attempts = 0,
                                    lastError = null,
                                    createdAt = System.currentTimeMillis(),
                                    kind = "create_file",
                                    rootId = rootId,
                                    dirPath = dirPath.trim('/'),
                                    fileName = source.name,
                                    payloadPath = target.absolutePath,
                                    payloadBytes = copiedBytes,
                                    payloadSha256 = copied.sha256,
                                ),
                            )
                            queued++
                            reservedBytes += copiedBytes
                        } catch (error: Exception) {
                            target.delete()
                            failures += ImportFailure(
                                source.name,
                                error.message ?: "Android could not copy this file into DocWorkspace.",
                            )
                        }
                    }
                }
            }
            ImportReport(queued, failures)
        }
    }

    /**
     * Queues a new file for the PC and returns immediately. Nothing is sent
     * here: the row is durable first, so a process death or a lost network
     * cannot lose a file the user believes they created.
     */
    suspend fun queueCreateFile(
        rootId: String,
        dirPath: String,
        name: String,
        content: String,
    ): String = withContext(Dispatchers.IO) {
        val asset = DocumentTemplates.assetForName(name)
        if (asset != null) {
            val bytes = appContext.assets.open(asset).use { it.readBytes() }
            return@withContext queueCreateBinaryPayload(rootId, dirPath, name, bytes)
        }
        val opId = UUID.randomUUID().toString()
        db.outboxDao().upsert(
            OutboxEntity(
                opId = opId,
                fileId = UUID.randomUUID().toString(),
                baseRev = 0,
                content = content,
                hostHash = null,
                state = "QUEUED",
                attempts = 0,
                lastError = null,
                createdAt = System.currentTimeMillis(),
                kind = "create_file",
                rootId = rootId,
                dirPath = dirPath.trim('/'),
                fileName = name,
            ),
        )
        opId
    }

    /**
     * Blank Office/PDF documents are real container files, not empty files with
     * impressive extensions. Bytes live in ordinary payload storage before the
     * outbox row so a crash can only leave a cleanup-safe orphan.
     */
    private suspend fun queueCreateBinaryPayload(
        rootId: String,
        dirPath: String,
        name: String,
        bytes: ByteArray,
    ): String {
        val opId = UUID.randomUUID().toString()
        val payload = files.payloadFile(opId)
        files.writeAtomicSynced(payload, bytes)
        val writtenHash = sha256File(payload)
        val expectedHash = sha256Bytes(bytes)
        if (!writtenHash.equals(expectedHash, ignoreCase = true) || payload.length() != bytes.size.toLong()) {
            files.delete(payload)
            throw IllegalStateException("the blank document template could not be copied byte-for-byte")
        }
        db.outboxDao().upsert(
            OutboxEntity(
                opId = opId,
                fileId = UUID.randomUUID().toString(),
                baseRev = 0,
                content = "",
                hostHash = null,
                state = "QUEUED",
                attempts = 0,
                lastError = null,
                createdAt = System.currentTimeMillis(),
                kind = "create_file",
                rootId = rootId,
                dirPath = dirPath.trim('/'),
                fileName = name,
                payloadPath = payload.absolutePath,
                payloadBytes = bytes.size.toLong(),
                payloadSha256 = expectedHash,
                payloadSentBytes = 0,
            ),
        )
        return opId
    }

    suspend fun queueCreateFolder(rootId: String, dirPath: String, name: String): String =
        withContext(Dispatchers.IO) {
            val opId = UUID.randomUUID().toString()
            db.outboxDao().upsert(
                OutboxEntity(
                    opId = opId,
                    fileId = UUID.randomUUID().toString(),
                    baseRev = 0,
                    content = "",
                    hostHash = null,
                    state = "QUEUED",
                    attempts = 0,
                    lastError = null,
                    createdAt = System.currentTimeMillis(),
                    kind = "create_folder",
                    rootId = rootId,
                    dirPath = dirPath.trim('/'),
                    fileName = name,
                ),
            )
            opId
        }

    /**
     * Create one folder directly while a connected picker is open. Unlike the
     * durable create-outbox path this is synchronous because the destination
     * must exist before a move/copy can target it; the op id and query
     * recovery still prevent a lost reply from becoming a duplicate or a
     * falsely reported outcome.
     */
    suspend fun createFolderNow(rootId: String, dirPath: String, name: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (db.hostDao().first() == null) {
                return@withContext Result.failure(
                    IllegalStateException("Connect to your PC to create a folder."),
                )
            }
            val cleanDir = dirPath.trim('/')
            val cleanName = name.trim()
            val relPath = if (cleanDir.isBlank()) cleanName else "$cleanDir/$cleanName"
            val opId = UUID.randomUUID().toString()
            val request = OpPushRequest(
                opId = opId,
                fileId = "",
                baseRev = 0,
                kind = "create_folder",
                contentB64 = "",
                rootId = rootId,
                dirPath = cleanDir,
                name = cleanName,
            )
            fun outcome(result: OpResult): Result<String> =
                if (result.status == "APPLIED") {
                    Result.success(relPath)
                } else {
                    Result.failure(
                        IllegalStateException(
                            result.detail?.takeIf { it.isNotBlank() }
                                ?: "The PC refused to create that folder.",
                        ),
                    )
                }

            try {
                outcome(withRoute { client -> client.pushOp(request) })
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val settled = try {
                    withRoute { client -> client.queryOp(opId) }
                } catch (alsoLost: Exception) {
                    null
                }
                when {
                    settled == null -> Result.failure(error)
                    settled.status == "IN_PROGRESS" || settled.status == "UNKNOWN_RECOVERY" ->
                        Result.failure(
                            IllegalStateException(
                                "The PC received this folder but has not confirmed it yet. " +
                                    "Refresh in a moment to see the result.",
                            ),
                        )
                    else -> outcome(settled)
                }
            }
        }

    /**
     * Rename, move and delete act on the PC straight away. The PC keeps the op
     * ledger, so a retry with the same id can never act twice; the phone shows
     * only what the PC says happened, including the resulting path.
     */
    suspend fun renameEntry(rootId: String, relPath: String, newName: String): Result<String> =
        changeEntry("rename", rootId, relPath, newName = newName, destDir = "")

    suspend fun moveEntry(rootId: String, relPath: String, destDir: String): Result<String> =
        changeEntry("move", rootId, relPath, newName = "", destDir = destDir)

    suspend fun deleteEntry(rootId: String, relPath: String): Result<String> =
        changeEntry("delete", rootId, relPath, newName = "", destDir = "")

    /**
     * Copy stays on the PC: the bytes are duplicated there, so a 200 MB video
     * never crosses the phone's network to come straight back.
     */
    suspend fun copyEntry(
        rootId: String,
        relPath: String,
        newName: String,
        destDir: String,
    ): Result<String> = changeEntry("copy", rootId, relPath, newName = newName, destDir = destDir)

    private suspend fun changeEntry(
        kind: String,
        rootId: String,
        relPath: String,
        newName: String,
        destDir: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        if (db.hostDao().first() == null) {
            return@withContext Result.failure(
                IllegalStateException("Connect to your PC to change files."),
            )
        }
        // One id for this intent. If the reply is lost, the same id makes the
        // next question idempotent: the PC proves from the disk whether the
        // change happened, instead of the phone guessing or acting twice.
        val opId = UUID.randomUUID().toString()
        val request = OpPushRequest(
            opId = opId,
            fileId = "",
            baseRev = 0,
            kind = kind,
            contentB64 = "",
            rootId = rootId,
            relPath = relPath,
            name = newName.takeIf { kind == "rename" || kind == "copy" },
            destDir = destDir.takeIf { kind == "move" || kind == "copy" },
        )
        try {
            applyEntryResult(withRoute { client -> client.pushOp(request) }, relPath)
                .onSuccess { newPath -> reconcileCacheAfterEntryChange(kind, rootId, relPath, newPath) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val settled = try {
                withRoute { client -> client.queryOp(opId) }
            } catch (alsoLost: Exception) {
                null
            }
            when {
                settled == null -> Result.failure(error)
                settled.status == "APPLIED" -> {
                    val newPath = settled.relPath ?: relPath
                    reconcileCacheAfterEntryChange(kind, rootId, relPath, newPath)
                    Result.success(newPath)
                }
                settled.status == "IN_PROGRESS" || settled.status == "UNKNOWN_RECOVERY" ->
                    Result.failure(
                        IllegalStateException(
                            "The PC received this change but has not confirmed it yet. " +
                                "Refresh in a moment to see the result.",
                        ),
                    )
                else -> applyEntryResult(settled, relPath)
                    .onSuccess { newPath -> reconcileCacheAfterEntryChange(kind, rootId, relPath, newPath) }
            }
        }
    }

    private fun applyEntryResult(result: OpResult, relPath: String): Result<String> =
        if (result.status == "APPLIED") {
            Result.success(result.relPath ?: relPath)
        } else {
            Result.failure(
                IllegalStateException(
                    result.detail?.takeIf { it.isNotBlank() }
                        ?: "The PC refused this change.",
                ),
            )
        }

    /**
     * Mirror a confirmed entry change into the local cache, so Home, recents
     * and offline lists never keep offering the old name or a deleted file.
     * The entry itself is a child of [relPath]; folder changes repoint every
     * cached path below them too. Copy changes nothing cached: the source
     * keeps its cached copy and the copy appears on the next folder refresh.
     * Runs inside changeEntry's IO context; failures here never undo the PC
     * change, they only leave the cache for the next sync to heal.
     */
    private suspend fun reconcileCacheAfterEntryChange(
        kind: String,
        rootId: String,
        relPath: String,
        newRelPath: String,
    ) {
        try {
            val dao = db.cacheDao()
            val name = newRelPath.substringAfterLast('/')
            when (kind) {
                "rename", "move" -> {
                    dao.updatePath(rootId, relPath, newRelPath, name)
                    dao.updatePathsBelow(rootId, "$relPath/", relPath, newRelPath)
                }
                "delete" -> {
                    dao.markHostDeleted(rootId, relPath)
                    dao.markHostDeletedBelow(rootId, "$relPath/")
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The PC change stands; the next sync reconciles the cache.
        }
    }

    suspend fun pendingCreates(): List<OutboxEntity> = db.outboxDao().creates()

    data class ExternalEditStart(
        val edit: ExternalEditEntity,
        val alreadyExisted: Boolean,
    )

    private fun scanExternalEdit(row: ExternalEditEntity): ExternalEditEntity {
        val staging = File(row.stagingPath)
        val exists = staging.isFile
        val size = if (exists) staging.length() else 0L
        val hash = if (exists) {
            runCatching { sha256File(staging) }.getOrDefault("")
        } else {
            ""
        }
        val state = ExternalEditPolicy.state(exists && hash.length == 64, row.originalSha256, hash)
        return row.copy(
            state = state,
            lastSha256 = hash,
            lastSize = size,
            updatedAt = System.currentTimeMillis(),
        )
    }

    /**
     * Starts or reopens write-back through another app. Reopening must never
     * overwrite the staging file: bytes written by the other app are user work
     * even when DocWorkspace was killed before it could inspect them.
     */
    suspend fun beginExternalEdit(fileId: String, fallbackName: String): Result<ExternalEditStart> =
        externalEditLock.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    db.externalEditDao().find(fileId)?.let { existing ->
                        return@runCatching ExternalEditStart(existing, alreadyExisted = true)
                    }
                    val cached = db.cacheDao().find(fileId)
                        ?: error("Download the PC copy before editing it in another app.")
                    if (cached.hostDeleted) {
                        error("The PC no longer has this file. Restore it before editing it in another app.")
                    }
                    if (db.draftDao().find(fileId) != null) {
                        error("This document already has an unsent text edit. Send or discard that edit before editing it in another app.")
                    }
                    if (db.outboxDao().activeFor(fileId) != null) {
                        error("This document already has a change waiting for the PC. Let it finish before editing it in another app.")
                    }
                    if (db.conflictDao().openFor(fileId) != null) {
                        error("Resolve this document's conflict before editing it in another app.")
                    }
                    val source = File(cached.localPath)
                    if (!source.isFile) {
                        error("The verified copy is no longer on this phone. Download it again before editing.")
                    }
                    if (cached.size >= 0 && source.length() != cached.size) {
                        error("The copy on this phone no longer has the byte count verified from the PC. Download it again before editing.")
                    }
                    val sourceHash = sha256File(source)
                    if (cached.localSha256.length == 64 && !sourceHash.equals(cached.localSha256, ignoreCase = true)) {
                        error("The copy on this phone no longer matches the bytes verified from the PC. Download it again before editing.")
                    }
                    val target = files.externalEditFile(fileId, cached.name.ifBlank { fallbackName })
                    files.copyAtomicSynced(source, target)
                    val stagedHash = sha256File(target)
                    if (!stagedHash.equals(sourceHash, ignoreCase = true) || target.length() != source.length()) {
                        files.delete(target)
                        error("The editing copy could not be verified byte-for-byte. Nothing was handed to another app.")
                    }
                    val now = System.currentTimeMillis()
                    val row = ExternalEditEntity(
                        fileId = fileId,
                        rootId = cached.rootId,
                        relPath = cached.relPath,
                        name = cached.name.ifBlank { fallbackName },
                        baseRev = cached.rev,
                        originalSha256 = sourceHash,
                        originalSize = source.length(),
                        stagingPath = target.absolutePath,
                        state = ExternalEditPolicy.STATE_OPEN,
                        lastSha256 = sourceHash,
                        lastSize = source.length(),
                        createdAt = now,
                        updatedAt = now,
                    )
                    db.externalEditDao().upsert(row)
                    ExternalEditStart(row, alreadyExisted = false)
                }
            }
        }

    /** Rehashes active staging copies after a return to the app. Missing/changed states are evidence, not guesses. */
    suspend fun refreshExternalEdits(): List<ExternalEditEntity> = externalEditLock.withLock {
        withContext(Dispatchers.IO) {
            db.externalEditDao().all().forEach { row ->
                val scanned = scanExternalEdit(row)
                if (scanned.state != row.state || scanned.lastSha256 != row.lastSha256 || scanned.lastSize != row.lastSize) {
                    db.externalEditDao().upsert(scanned)
                }
            }
            db.externalEditDao().all()
        }
    }

    suspend fun externalEdits(): List<ExternalEditEntity> = withContext(Dispatchers.IO) {
        db.externalEditDao().all()
    }

    /**
     * Turns a changed staging copy into an ordinary durable replace operation.
     * The outbox row and removal of the external-edit record commit together:
     * after this point the payload belongs to the sync queue and cannot become
     * ownerless if the process dies between those writes.
     */
    suspend fun queueExternalEdit(fileId: String): Result<String> = externalEditLock.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val row = db.externalEditDao().find(fileId)
                    ?: error("That editing session is no longer on this phone.")
                val scanned = scanExternalEdit(row)
                db.externalEditDao().upsert(scanned)
                when (scanned.state) {
                    ExternalEditPolicy.STATE_MISSING -> error("The edited copy is missing from this phone, so nothing was sent. The original PC file was not changed.")
                    ExternalEditPolicy.STATE_OPEN -> error("The editing copy has not changed. There is nothing to send to the PC.")
                }
                if (db.draftDao().find(fileId) != null) {
                    error("A text draft appeared for this document. Resolve that before sending the external edit.")
                }
                if (db.outboxDao().activeFor(fileId) != null) {
                    error("This document already has a change waiting for the PC.")
                }
                if (db.conflictDao().openFor(fileId) != null) {
                    error("Resolve this document's conflict before sending the external edit.")
                }
                val opId = UUID.randomUUID().toString()
                val payloadTarget = files.payloadFile(opId)
                val staging = File(scanned.stagingPath)
                // Queueing must freeze the bytes. The other app can still hold
                // the original staging file open, so renaming it would not stop
                // later writes; copy into outbox-owned payload storage instead.
                files.copyAtomicSynced(staging, payloadTarget)
                val payloadHash = sha256File(payloadTarget)
                val sourceAfterCopy = sha256File(staging)
                if (!payloadHash.equals(scanned.lastSha256, ignoreCase = true) ||
                    !sourceAfterCopy.equals(scanned.lastSha256, ignoreCase = true)
                ) {
                    files.delete(payloadTarget)
                    error("The editing copy changed while it was being frozen for sync. Nothing was sent; finish saving in the other app and try again.")
                }
                val op = OutboxEntity(
                    opId = opId,
                    fileId = fileId,
                    baseRev = scanned.baseRev,
                    content = "",
                    hostHash = null,
                    state = "QUEUED",
                    attempts = 0,
                    lastError = null,
                    createdAt = System.currentTimeMillis(),
                    kind = "replace_content",
                    rootId = scanned.rootId,
                    dirPath = scanned.relPath.substringBeforeLast('/', ""),
                    fileName = scanned.name,
                    payloadPath = payloadTarget.absolutePath,
                    payloadBytes = scanned.lastSize,
                    payloadSha256 = scanned.lastSha256,
                    payloadSentBytes = 0,
                )
                db.withTransaction {
                    db.outboxDao().upsert(op)
                    db.externalEditDao().delete(fileId)
                }
                // Ownership has moved to the frozen outbox payload. Removing the
                // handoff copy after the database transition cannot strand user
                // work, and a crash leaves only a safe orphan for startup cleanup.
                files.delete(staging)
                opId
            }
        }
    }

    /**
     * A crash before the durable row commits can leave only the never-handed-over
     * copy or a `.part` temporary. Those bytes cannot be user edits because the
     * file is not handed to another app until after the row exists, so they are
     * safe to remove; every referenced staging file is preserved.
     */
    suspend fun cleanupOrphanExternalEditFiles(): Int = externalEditLock.withLock {
        withContext(Dispatchers.IO) {
            val keep = db.externalEditDao().all().map { File(it.stagingPath).absolutePath }.toSet()
            var removed = 0
            files.externalEditDir.listFiles()?.forEach { file ->
                if (file.absolutePath !in keep && file.delete()) removed++
            }
            removed
        }
    }

    /** Explicitly abandons an editing session. The PC original is untouched; only the separate staging copy is removed. */
    suspend fun discardExternalEdit(fileId: String): Boolean = externalEditLock.withLock {
        withContext(Dispatchers.IO) {
            val row = db.externalEditDao().find(fileId) ?: return@withContext false
            db.externalEditDao().delete(fileId)
            files.delete(File(row.stagingPath))
            true
        }
    }

    data class RenameCreateResult(
        val renamed: Boolean,
        val newOpId: String? = null,
        val reason: String? = null,
    )

    /**
     * A collision/refusal is not a dead end. Changing the requested name is a
     * new host operation, not a mutation of the rejected op id: the PC's op
     * ledger is allowed to remember the old rejection forever. Binary payload
     * ownership moves atomically at the database level; the bytes themselves
     * never need to be copied again.
     */
    suspend fun renameFailedCreate(opId: String, requestedName: String): RenameCreateResult = importLock.withLock {
        withContext(Dispatchers.IO) {
            val op = db.outboxDao().find(opId)
                ?: return@withContext RenameCreateResult(false, reason = "That creation is no longer waiting on this phone.")
            if (op.state != "FAILED") {
                return@withContext RenameCreateResult(false, reason = "Only a creation that has already failed can be renamed safely.")
            }
            if (op.kind != "create_file" && op.kind != "create_folder") {
                return@withContext RenameCreateResult(false, reason = "Only new files and folders can be renamed before creation.")
            }
            if (op.payloadSentBytes > 0) {
                return@withContext RenameCreateResult(
                    false,
                    reason = "The PC has already confirmed part of this upload. Discard it and import again with the new name instead.",
                )
            }
            val name = requestedName.trim()
            NewItemName.problem(name, op.kind == "create_folder")?.let {
                return@withContext RenameCreateResult(false, reason = it)
            }
            val collision = db.outboxDao().creates().any {
                it.opId != op.opId &&
                    it.rootId == op.rootId &&
                    it.dirPath == op.dirPath &&
                    it.fileName.equals(name, ignoreCase = true) &&
                    it.state != "FAILED"
            }
            if (collision) {
                return@withContext RenameCreateResult(
                    false,
                    reason = "A file with that name is already waiting to be created here.",
                )
            }
            if (op.payloadPath.isNotBlank()) {
                val valid = runCatching {
                    val payload = OutboxPayload.backingFileFor(op)
                    op.payloadSha256.length != 64 || sha256File(payload).equals(op.payloadSha256, ignoreCase = true)
                }.getOrDefault(false)
                if (!valid) {
                    return@withContext RenameCreateResult(
                        false,
                        reason = "The saved bytes changed before they reached the PC. Discard this copy and share or import the file again.",
                    )
                }
            }
            val newOpId = UUID.randomUUID().toString()
            db.withTransaction {
                db.outboxDao().upsert(
                    op.copy(
                        opId = newOpId,
                        fileName = name,
                        state = "QUEUED",
                        attempts = 0,
                        lastError = null,
                        lastAttemptAt = 0,
                        payloadSentBytes = 0,
                    ),
                )
                db.outboxDao().delete(op.opId)
            }
            RenameCreateResult(true, newOpId = newOpId)
        }
    }

    /**
     * Discards a create that has not become uncertain. FAILED is terminal;
     * QUEUED is not currently being sent, so cancellation is a real choice.
     * UNKNOWN/SYNCING/ACKNOWLEDGED rows stay visible because the PC may already
     * have completed them. A partial resumable upload is cancelled on the PC
     * best-effort; even if that cleanup cannot be reached, the staged bytes are
     * inert host-owned temp data and never become the user's file.
     */
    suspend fun discardCreate(opId: String): Boolean = withContext(Dispatchers.IO) {
        val op = db.outboxDao().find(opId) ?: return@withContext false
        if (op.state != "FAILED" && op.state != "QUEUED") return@withContext false
        if (op.kind == "create_file" && op.payloadPath.isNotBlank()) {
            runCatching {
                kotlinx.coroutines.withTimeoutOrNull(1_500) { api()?.cancelUpload(opId) }
            }
        }
        db.outboxDao().delete(opId)
        OutboxPayload.deleteFor(op)
        true
    }

    suspend fun retryUnknown(): SyncEngine.Report = withContext(Dispatchers.IO) { engine.retryUnknown() }

    suspend fun retryFailed(): Int = withContext(Dispatchers.IO) { engine.retryFailed() }

    suspend fun conflicts(): List<ConflictEntity> = db.conflictDao().open()

    suspend fun keepMine(conflict: ConflictEntity): SyncEngine.Report = engine.keepMine(conflict)

    suspend fun keepHost(conflict: ConflictEntity): Boolean = engine.keepHost(conflict)

    suspend fun keepBoth(conflict: ConflictEntity): Boolean = engine.keepBoth(conflict)

    suspend fun pendingOps(): List<OutboxEntity> = db.outboxDao().all()

    suspend fun counts(): Pair<Int, Int> = withContext(Dispatchers.IO) {
        // A draft with no outbox row is still an edit the PC has never seen.
        // Counting only outbox rows made Home say "Everything is in step"
        // while two documents said "Saved on this phone".
        val held = db.outboxDao().all().map { it.fileId }.toSet()
        val unqueuedDrafts = db.draftDao().all().count { it.fileId !in held }
        (db.outboxDao().pendingCount() + unqueuedDrafts) to db.conflictDao().openCount()
    }

    suspend fun drafts(): List<DraftEntity> = db.draftDao().all()

    data class StorageStats(
        val used: Long,
        val quota: Long,
        val free: Long,
        val cache: Long,
        val offline: Long,
        val journal: Long,
        val copies: List<File>,
        val entries: List<CacheEntry>,
        /** One-pass byte evidence for cache/offline files, keyed by absolute path. */
        val entryFileBytes: Map<String, Long>,
        val partials: List<FileStore.PartialDownload>,
        val partialBytes: Long,
    )

    suspend fun storageStats(): StorageStats = withContext(Dispatchers.IO) {
        coroutineScope {
            // Large offline libraries make the directory inventory and the Room
            // read independently expensive. They only meet in the final accounting
            // below, so they run together instead of adding their latencies one
            // after another.
            val inventoryDeferred = async { files.contentInventory() }
            val copiesBytesDeferred = async { files.sizeOf(files.copiesDir) }
            val journalBytesDeferred = async {
                files.sizeOf(files.journalDir) + files.sizeOf(files.payloadDir) + files.sizeOf(files.externalEditDir)
            }
            val thumbnailBytesDeferred = async { files.sizeOf(File(appContext.cacheDir, "thumbs")) }
            val conflictBytesDeferred = async { files.sizeOf(files.conflictDir) }
            val copiesDeferred = async { files.localCopies() }
            val entriesDeferred = async { db.cacheDao().all() }
            val freeDeferred = async { files.freeBytes() }

            val inventory = inventoryDeferred.await()
            val partials = inventory.partials
            val contentBytes = inventory.fileBytes
            fun partialBytesIn(dir: File): Long = partials
                .filter { it.file.parentFile == dir }
                .sumOf { it.bytes + it.progressFile.length() }
            val cachePrefix = files.cacheDir.absolutePath + File.separator
            val offlinePrefix = files.offlineDir.absolutePath + File.separator
            var cacheTotal = 0L
            var offlineTotal = 0L
            contentBytes.forEach { (path, bytes) ->
                when {
                    path.startsWith(cachePrefix) -> cacheTotal += bytes
                    path.startsWith(offlinePrefix) -> offlineTotal += bytes
                }
            }
            val cachePartialBytes = partialBytesIn(files.cacheDir)
            val offlinePartialBytes = partialBytesIn(files.offlineDir)
            val copiesBytes = copiesBytesDeferred.await()
            val journalBytes = journalBytesDeferred.await()
            val thumbnailBytes = thumbnailBytesDeferred.await()
            val conflictBytes = conflictBytesDeferred.await()
            StorageStats(
                used = cacheTotal + offlineTotal + copiesBytes + journalBytes + conflictBytes + thumbnailBytes,
                quota = secrets.storageQuotaBytes,
                free = freeDeferred.await(),
                cache = cacheTotal - cachePartialBytes + thumbnailBytes,
                offline = offlineTotal - offlinePartialBytes,
                journal = journalBytes,
                copies = copiesDeferred.await(),
                entries = entriesDeferred.await(),
                entryFileBytes = contentBytes,
                partials = partials,
                partialBytes = partials.sumOf { it.bytes + it.progressFile.length() },
            )
        }
    }

    suspend fun deletePartialDownload(partial: FileStore.PartialDownload) = withContext(Dispatchers.IO) {
        files.deletePartialDownload(partial)
    }

    suspend fun setQuota(bytes: Long) {
        secrets.storageQuotaBytes = bytes
    }

    /** Evicts regenerable thumbnails, then least-recently-used unpinned content. Never touches drafts or pinned files. */
    suspend fun evictToFree(bytes: Long): Long = withContext(Dispatchers.IO) {
        val protected = db.draftDao().all().map { it.fileId }.toSet() +
            db.outboxDao().all().filter { it.state != "FAILED" }.map { it.fileId }
        val entries = db.cacheDao().all()
        val candidates = entries
            .filter { !it.pinned && it.fileId !in protected }
            .map { StoragePolicy.EvictionCandidate(it.fileId, it.size, it.lastAccess) }
        var freed = 0L
        // Derived thumbnails are the safest bytes to reclaim first: they are
        // presentation artifacts and can be fetched or decoded again, unlike a
        // verified document copy the person may expect to reopen quickly.
        val thumbnailDir = File(appContext.cacheDir, "thumbs")
        val thumbnailBytes = thumbnailDir.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length().coerceAtLeast(0) }
        if (thumbnailBytes > 0 && thumbnailDir.deleteRecursively()) {
            ThumbnailMemory.clear()
            freed += thumbnailBytes
        }
        val remainingNeeded = (bytes - freed).coerceAtLeast(0)
        for (candidate in StoragePolicy.evictionPlan(candidates, remainingNeeded)) {
            val entry = entries.first { it.fileId == candidate.fileId }
            files.delete(File(entry.localPath))
            db.cacheDao().delete(entry.fileId)
            db.offlineTextDao().delete(entry.fileId)
            db.offlineTextDao().deleteIndexState(entry.fileId)
            freed += candidate.size
        }
        freed
    }

    suspend fun deleteLocalCopy(file: File) = withContext(Dispatchers.IO) { files.delete(file) }

    private fun deviceName(): String = android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android device"

    private fun pairingMessage(error: String?): String = when (error) {
        "PAIRING_CODE_INVALID", "INVALID_CODE", "CODE_EXPIRED" ->
            "That code is wrong or expired. Generate a new one on the PC."
        "PROTO_VERSION_MISMATCH", "PROTO_MISMATCH" ->
            "The PC is running a different protocol version."
        null, "" -> "Pairing failed"
        else -> "Pairing failed ($error)"
    }

    private fun errorCode(body: String): String? = try {
        org.json.JSONObject(body).optString("error").takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    companion object {
        @Volatile
        private var instance: Repository? = null

        fun get(context: Context): Repository = instance ?: synchronized(this) {
            instance ?: Repository(
                context = context.applicationContext,
                db = AppDatabase.get(context),
                files = FileStore(context.applicationContext),
                secrets = SecureStore(context.applicationContext),
            ).also { instance = it }
        }
    }
}
