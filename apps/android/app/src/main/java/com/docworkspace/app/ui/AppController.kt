package com.docworkspace.app.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.docworkspace.app.core.AutoSyncPolicy
import com.docworkspace.app.core.OnboardingFlow
import com.docworkspace.app.core.OnboardingStep
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.HostEntity
import com.docworkspace.app.data.IncomingShareEntity
import com.docworkspace.app.core.ContactRecency
import com.docworkspace.app.core.HostAddress
import com.docworkspace.app.core.ProbeSchedule
import com.docworkspace.app.core.RemotePhoneAccess
import com.docworkspace.app.core.RemotePhoneFacts
import com.docworkspace.app.core.SyncOutcome
import com.docworkspace.app.data.ConnectionProbe
import com.docworkspace.app.data.RemoteAccessProof
import com.docworkspace.app.data.HostRouteStore
import com.docworkspace.app.data.Diagnostics
import com.docworkspace.app.ShareCopyBus
import com.docworkspace.app.ShareCopyService
import com.docworkspace.app.data.Repository
import com.docworkspace.app.net.FailureKind
import com.docworkspace.app.net.HostFailure
import com.docworkspace.app.sync.SyncEngine
import com.docworkspace.app.sync.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

enum class Tab(val label: String, val icon: DocIconKind, val visible: Boolean = true) {
    HOME("Home", DocIconKind.Home),
    BROWSE("Files", DocIconKind.Folder),
    OFFLINE("Offline", DocIconKind.Cloud),
    CONFLICTS("Review", DocIconKind.Alert),
    SETTINGS("Settings", DocIconKind.Settings),
    /** Reached from Settings, not a peer destination in the bars. */
    STORAGE("Storage", DocIconKind.Storage, visible = false),
    ;

    /** Navigation should look calm when Review has no attention-bearing work. */
    fun navigationIcon(badge: Int): DocIconKind =
        if (this == CONFLICTS && badge <= 0) DocIconKind.Review else icon
}

/** What the phone currently knows about the PC. */
enum class Connection {
    CHECKING,
    ONLINE,
    OFFLINE,
    ACCESS_REFUSED,
    CERTIFICATE_REFUSED,
}

data class EditTarget(
    val fileId: String,
    val name: String,
    val rootId: String,
    val relPath: String,
    val editable: Boolean,
    /** text, markdown, json or xml; drives typography and affordances. */
    val capability: String = "text",
)

data class ViewerSequenceItem(
    val fileId: String,
    val name: String,
    val rootId: String,
    val relPath: String,
    val capability: String,
    val mime: String,
    val size: Long,
    val rev: Long,
)

data class ViewerTarget(
    val fileId: String,
    val name: String,
    val rootId: String,
    val relPath: String,
    /** pdf or image. Other formats still belong to a suitable external app. */
    val capability: String,
    val mime: String = "",
    val size: Long = -1,
    val rev: Long = 0,
    /** Visible-image order owned by the browsing view; never a claim about the whole folder. */
    val imageSequence: List<ViewerSequenceItem> = emptyList(),
    val imageSequenceIndex: Int = -1,
)

data class Notice(
    val title: String,
    val body: String,
    val tone: Tone,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
)

/** Short-lived non-blocking confirmation; warnings and decisions still use [Notice]. */
data class TransientNotice(val text: String, val tone: Tone, val id: Long)

/**
 * Application-level state: who the host is, which tab is open, which document
 * is being edited and the shared sync status. Screen-local state (the current
 * folder, the text being typed) stays in the screen that owns it.
 */
class AppController(
    val repo: Repository,
    private val scope: CoroutineScope,
    private val context: Context,
) {
    private val prefs = context.getSharedPreferences("docworkspace", Context.MODE_PRIVATE)
    private val diagnostics = Diagnostics.get(context)

    var host by mutableStateOf<HostEntity?>(null)
        private set
    /** Focused re-pairing flow for a revoked credential. Local copies stay in place underneath it. */
    var pairingRecovery by mutableStateOf(false)
        private set
    /** False only until the first durable pairing lookup has finished; a null host before then is unknown, not proof of a new phone. */
    var hostLoaded by mutableStateOf(false)
        private set
    var connection by mutableStateOf(Connection.CHECKING)
        private set
    /** The address that answered the latest probe, when one did. */
    var activeRoute by mutableStateOf<String?>(null)
        private set
    var activeRouteKind by mutableStateOf<HostAddress.RouteKind?>(null)
        private set
    /** Latest authenticated proof that a private-network route reached this same pinned PC. */
    var remoteAccessProof by mutableStateOf<RemoteAccessProof?>(null)
        private set
    /** Phone-side Tailscale/VPN evidence. It never proves the right account or network by itself. */
    var remotePhoneFacts by mutableStateOf<RemotePhoneFacts?>(null)
        private set
    var testingRoute by mutableStateOf<String?>(null)
        private set
    /** The precise reason access is not usable; null while online or still checking. */
    var connectionFailure by mutableStateOf<HostFailure?>(null)
    /** Last authenticated proof that this exact pinned PC answered. Evidence, not a current reachability claim. */
    var lastConnectedAt by mutableStateOf(prefs.getLong("last_connected_at", 0L).takeIf { it > 0 })
        private set
    private var connectionProbeGeneration = 0
    private var lastLoggedConnection: Connection? = null
    private val draftAutosyncGenerations = mutableMapOf<String, Long>()

    @Volatile
    private var foreground = false
    val connected: Boolean get() = connection == Connection.ONLINE
    var introDone by mutableStateOf(prefs.getBoolean("intro_done", false))
        private set
    /** User choice, persisted; automatic sync is genuinely off, not just hidden. */
    var syncPaused by mutableStateOf(prefs.getBoolean("sync_paused", false))
        private set
    // The workspace is the home: the app opens into the files, not onto a
    // status dashboard. A-98.
    var tab by mutableStateOf(Tab.BROWSE)
        private set
    var editing by mutableStateOf<EditTarget?>(null)
        private set
    var viewing by mutableStateOf<ViewerTarget?>(null)
        private set

    /** Last folder visited in Browse; survives rotation, resizes and tab changes. */
    var browseRootId by mutableStateOf<String?>(prefs.getString("browse_root", null))
        private set
    var browsePath by mutableStateOf(prefs.getString("browse_path", "") ?: "")
        private set
    var pendingCount by mutableStateOf(0)
    var offlineCount by mutableStateOf(0)
        private set
    var conflictCount by mutableStateOf(0)
        private set
    var syncing by mutableStateOf(false)
        private set
    var lastSyncedAt by mutableStateOf<Long?>(null)
        private set
    /** Every edit still owed to the PC, with its real stage. */
    var syncIssues by mutableStateOf<List<SyncEngine.SyncIssue>>(emptyList())
        private set
    /** Generation asking Settings to bring its Sync details card into view. */
    var syncDetailsFocusGeneration by mutableStateOf(0)
        private set
    var lastSyncSummary by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<Notice?>(null)
    var transientNotice by mutableStateOf<TransientNotice?>(null)
        private set

    /** Incremented after external-edit staging bytes are rehashed on return to the app. */
    var externalEditScanVersion by mutableStateOf(0)
        private set
    @Volatile
    private var externalEditScanRunning = false

    /** Shared bytes already copied privately on this phone but not yet assigned to a PC folder. */
    var incomingShares by mutableStateOf<List<IncomingShareEntity>>(emptyList())
        private set
    var incomingSharePreparing by mutableStateOf(false)
        private set
    var incomingShareBusy by mutableStateOf(false)
        private set
    var incomingShareProblem by mutableStateOf<String?>(null)
        private set
    /** A redelivered/already handled share awaiting the user's explicit choice to receive it again. */
    var blockedShareRetry by mutableStateOf<Pair<String, List<Uri>>?>(null)
        private set
    private var hiddenIncomingShareBatches by mutableStateOf(setOf<String>())
    private var incomingSharePreparationJobs = 0

    private val lastNetworkTriggeredProbeAt = AtomicLong(0L)

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onSystemNetworkChanged()
        override fun onLost(network: Network) = onSystemNetworkChanged()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = onSystemNetworkChanged()
    }

    /**
     * Android already knows when Wi-Fi/cellular/VPN transport changes. Use that
     * signal to reprobe quickly instead of making a remote user wait for the
     * periodic timer. Debounced because capability callbacks can arrive in bursts.
     */
    private fun onSystemNetworkChanged() {
        val now = System.currentTimeMillis()
        val last = lastNetworkTriggeredProbeAt.get()
        if (now - last < 4_000L || !lastNetworkTriggeredProbeAt.compareAndSet(last, now)) return
        scope.launch {
            refreshRemotePhoneFacts()
            if (host != null) {
                diagnostics.record("network", "Android network transport changed; rechecking the pinned PC routes")
                checkConnection()
            }
        }
    }

    // Push-channel sync: while the app is open, one long-poll per share asks
    // the PC to hold the answer until its index fingerprint moves. A change
    // enqueues the ordinary sync immediately — pinned copies follow their
    // upstream revision within seconds and journal edits leave the phone,
    // instead of waiting for the periodic worker. Everything still degrades
    // to exactly the previous behavior when the app is closed, the route is
    // down, or the host is old: the periodic worker and manual sync carry on.
    private val pushWatchJobs = mutableMapOf<String, kotlinx.coroutines.Job>()

    private fun reconcilePushWatches(shares: List<com.docworkspace.app.net.RootDto>) {
        val wanted = shares.map { it.rootId }.toSet()
        for (stale in pushWatchJobs.keys - wanted) {
            pushWatchJobs.remove(stale)?.cancel()
        }
        for (id in wanted - pushWatchJobs.keys) {
            pushWatchJobs[id] = scope.launch { watchShareForChanges(id) }
        }
    }

    private fun stopPushWatches() {
        for (job in pushWatchJobs.values) job.cancel()
        pushWatchJobs.clear()
    }

    private suspend fun watchShareForChanges(rootId: String) {
        var baseline = ""
        var failures = 0
        while (true) {
            val started = System.nanoTime()
            val state = repo.liveIndexState(rootId, since = baseline, waitMs = com.docworkspace.app.core.LivePollTiming.WAIT_MS)
            if (state == null) {
                failures += 1
                if (failures == 1) checkConnection()
                kotlinx.coroutines.delay(com.docworkspace.app.core.LivePollTiming.failureDelayMs(failures))
                continue
            }
            failures = 0
            val moved = baseline.isNotEmpty() && baseline != state.fingerprint
            baseline = state.fingerprint
            if (moved) {
                SyncWorker.requestNow(context)
                continue
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            val pause = com.docworkspace.app.core.LivePollTiming.unchangedDelayMs(elapsedMs, fallbackMs = 4_000)
            if (pause > 0) kotlinx.coroutines.delay(pause)
        }
    }

    fun start() {
        runCatching {
            context.getSystemService(ConnectivityManager::class.java)
                ?.registerDefaultNetworkCallback(networkCallback)
        }
        // The registration callback itself is startup noise, not a user network
        // change. Real changes after this short window still reprobe promptly.
        lastNetworkTriggeredProbeAt.set(System.currentTimeMillis())
        // The paired-host row decides which shell can render. Do not hold it
        // behind crash recovery or filesystem cleanup; those repairs are
        // important, but they can continue beside the first usable frame.
        refreshHost()
        scope.launch {
            // Rebuild drafts whose journal file survived a crash that killed the
            // process before the Room row was written.
            diagnostics.record("startup", "Android app started")
            val recoveredDrafts = withContext(Dispatchers.IO) {
                val recovered = repo.recoverOrphanDrafts()
                repo.cleanupOrphanImportPayloads()
                repo.cleanupOrphanExternalEditFiles()
                recovered
            }
            if (recoveredDrafts > 0) {
                diagnostics.record("startup", "recovered $recoveredDrafts journaled drafts after an interrupted app shutdown")
            }
            refreshIncomingShares()
            refreshRemotePhoneFacts()
        }
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(
                    ProbeSchedule.foregroundDelayMs(
                        online = connection == Connection.ONLINE,
                        pendingCount = pendingCount,
                    ),
                )
                if (foreground && host != null && connection != Connection.CHECKING && ProbeSchedule.shouldProbe(syncing)) {
                    checkConnection()
                }
            }
        }
        scope.launch {
            // Reconcile push watches with the shares the phone knows about.
            // Foreground-only: background recovery belongs to WorkManager.
            while (true) {
                if (foreground && host != null && connection == Connection.ONLINE) {
                    reconcilePushWatches(withContext(Dispatchers.IO) { repo.cachedShares() })
                } else if (pushWatchJobs.isNotEmpty()) {
                    stopPushWatches()
                }
                kotlinx.coroutines.delay(6_000)
            }
        }
        scope.launch {
            ShareCopyBus.events.collect { completion ->
                finishIncomingSharePreparation(completion.report, completion.uris)
            }
        }
        scope.launch {
            repo.pinnedCountFlow().collect { offlineCount = it }
        }
        SyncWorker.schedulePeriodic(context)
    }

    /** Probing is a foreground cadence; background recovery belongs to WorkManager. */
    fun setForeground(value: Boolean) {
        val becameForeground = value && !foreground
        foreground = value
        if (becameForeground) {
            refreshRemotePhoneFacts()
            scanExternalEdits()
        }
    }

    fun refreshRemotePhoneFacts() {
        remotePhoneFacts = RemotePhoneAccess.detect(context)
    }

    /** Returning from another editor is the moment staging bytes can truthfully change. */
    fun scanExternalEdits() {
        if (externalEditScanRunning) return
        externalEditScanRunning = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { repo.refreshExternalEdits() }
                externalEditScanVersion += 1
            } finally {
                externalEditScanRunning = false
            }
        }
    }

    fun setSyncPause(paused: Boolean) {
        syncPaused = paused
        prefs.edit().putBoolean("sync_paused", paused).apply()
        if (paused) {
            notice = Notice(
                "Sync paused",
                "Your edits stay saved on this phone. Resume whenever you want them sent to the PC.",
                Tone.INFO,
            )
        } else {
            syncNow(announce = false, force = true)
        }
    }

    fun onboardingStep(): OnboardingStep =
        OnboardingFlow.resume(
            stored = prefs.getString(OnboardingFlow.STEP_KEY, null),
            hasHost = host != null,
            introDone = introDone,
        )

    fun rememberOnboardingStep(step: OnboardingStep) {
        prefs.edit().putString(OnboardingFlow.STEP_KEY, OnboardingFlow.storedValue(step)).apply()
    }

    fun startPairingRecovery() {
        pairingRecovery = true
    }

    fun cancelPairingRecovery() {
        pairingRecovery = false
    }

    fun finishPairingRecovery() {
        pairingRecovery = false
        completeIntro()
        showTransient("Paired again — phone copies kept")
    }

    /** Called only after the PC issued a token and the workspace is usable. */
    fun completeIntro() {
        introDone = true
        prefs.edit()
            .putBoolean("intro_done", true)
            .putString(OnboardingFlow.STEP_KEY, OnboardingFlow.storedValue(OnboardingStep.DONE))
            .apply()
        tab = Tab.HOME
        refreshHost()
    }

    fun refreshHost() {
        scope.launch {
            host = repo.host()
            hostLoaded = true
            remoteAccessProof = withContext(Dispatchers.IO) { repo.remoteAccessProof() }
            refreshCounts()
            if (host != null) checkConnection()
        }
    }

    /**
     * Adds or promotes only a route to the paired PC. The identity and the
     * pinned certificate are untouched, so this cannot silently trust a
     * different PC. An unreachable route may be saved intentionally, but the
     * notice says so instead of pretending remote access was proven.
     */
    fun addHostRoute(raw: String) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.addHostRoute(raw) }
            result.onSuccess { addition ->
                diagnostics.record("routes", "route ${addition.url} saved; verified=${addition.verified}")
                host = repo.host()
                connection = Connection.CHECKING
                notice = if (addition.verified) {
                    Notice(
                        if (addition.alreadySaved) "Route verified" else "Route verified and saved",
                        "${addition.url} answered with the pinned certificate for ${host?.name ?: "your PC"}.",
                        Tone.SUCCESS,
                    )
                } else {
                    Notice(
                        "Route saved — not answering now",
                        "${addition.url} was saved for later, but it did not answer from this phone just now. " +
                            "It will be tried only with the same pinned certificate.",
                        Tone.WARNING,
                    )
                }
                checkConnection()
            }.onFailure { error ->
                val detail = (error as? HostFailure)
                    ?.let { "${it.detail} ${it.action}" }
                    ?: error.message ?: "Use https://address:port"
                notice = Notice(
                    "That route was not saved",
                    detail,
                    Tone.WARNING,
                )
            }
        }
    }

    /** Removes a dead fallback route while always keeping one route to the PC. */
    fun removeHostRoute(raw: String) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.removeHostRoute(raw) }
            result.onSuccess { removed ->
                diagnostics.record("routes", "route $removed removed")
                host = repo.host()
                connection = Connection.CHECKING
                notice = Notice(
                    "Route removed",
                    "$removed will no longer be tried. The pairing and pinned certificate did not change.",
                    Tone.INFO,
                )
                checkConnection()
            }.onFailure { error ->
                notice = Notice(
                    "Route was not removed",
                    error.message ?: "The route list was not changed.",
                    Tone.WARNING,
                )
            }
        }
    }

    private suspend fun refreshCounts() {
        val (pending, conflicts) = withContext(Dispatchers.IO) { repo.counts() }
        pendingCount = pending
        conflictCount = conflicts
    }

    private fun logConnectionState(state: Connection, message: String, level: String = "info") {
        if (lastLoggedConnection == state) return
        lastLoggedConnection = state
        diagnostics.record("connection", message, level = level)
    }

    /**
     * Asks whether the PC is genuinely usable now: the pinned certificate must
     * match and an authenticated request must be accepted. Never throws.
     */
    fun checkConnection() {
        val paired = host
        if (paired == null) {
            connection = Connection.OFFLINE
            activeRoute = null
            activeRouteKind = null
            connectionFailure = null
            return
        }
        if (connection != Connection.ONLINE) connection = Connection.CHECKING
        val generation = ++connectionProbeGeneration
        scope.launch {
            var probe = try {
                withContext(Dispatchers.IO) { repo.probeConnection() }
            } catch (error: Exception) {
                ConnectionProbe.Refused(paired.baseUrl, HostFailure.from(error))
            }
            // Saved routes are tried before discovery. Discovery is only a
            // recovery mechanism for a changed address, and only exact saved
            // host identity may be accepted from it.
            if (probe is ConnectionProbe.Unreachable) {
                val rediscovered = try {
                    withContext(Dispatchers.IO) { repo.rediscoverPairedHost() }
                } catch (_: Exception) {
                    false
                }
                if (rediscovered) {
                    probe = try {
                        withContext(Dispatchers.IO) { repo.probeConnection() }
                    } catch (error: Exception) {
                        ConnectionProbe.Refused(paired.baseUrl, HostFailure.from(error))
                    }
                }
            }
            if (generation != connectionProbeGeneration) return@launch
            val routeMeta = HostAddress.decodeRouteMeta(paired.routeMeta) +
                ((probe as? ConnectionProbe.Online)?.let { HostRouteStore.healthRouteMeta(it.health) } ?: emptyMap())
            when (probe) {
                is ConnectionProbe.Online -> {
                    val recovered = connection != Connection.ONLINE
                    connection = Connection.ONLINE
                    lastConnectedAt = System.currentTimeMillis()
                    prefs.edit().putLong("last_connected_at", lastConnectedAt ?: 0L).apply()
                    activeRoute = probe.route
                    activeRouteKind = HostAddress.routeKind(probe.route, routeMeta[probe.route])
                    connectionFailure = null
                    logConnectionState(Connection.ONLINE, "PC reachable through ${probe.route}")
                    // Routes can be promoted by the probe; surface the learned
                    // primary in Settings without waiting for the next launch.
                    host = repo.host()
                    // A host process restart is invisible to Android's network
                    // callbacks. Once the authenticated probe proves the PC is
                    // genuinely back, queued work should continue rather than
                    // wait for a periodic worker or a manual Sync now tap.
                    if (recovered && pendingCount > 0 && !syncPaused) {
                        syncNow(announce = false, force = true)
                    }
                }
                is ConnectionProbe.Refused -> {
                    activeRoute = probe.route
                    activeRouteKind = HostAddress.routeKind(probe.route, routeMeta[probe.route])
                    connectionFailure = probe.failure
                    connection = when (probe.failure.kind) {
                        FailureKind.TLS -> Connection.CERTIFICATE_REFUSED
                        FailureKind.REVOKED, FailureKind.NOT_PAIRED -> Connection.ACCESS_REFUSED
                        else -> Connection.OFFLINE
                    }
                    logConnectionState(
                        connection,
                        "access state is $connection through ${probe.route}: ${probe.failure.kind}",
                        level = "error",
                    )
                }
                is ConnectionProbe.Unreachable -> {
                    connection = Connection.OFFLINE
                    activeRoute = null
                    activeRouteKind = null
                    connectionFailure = probe.failure
                    logConnectionState(Connection.OFFLINE, "PC became unreachable", level = "error")
                }
            }
            remoteAccessProof = withContext(Dispatchers.IO) { repo.remoteAccessProof() }
        }
    }

    /** Checks one route without changing its order or hiding a negative result. */
    fun testHostRoute(raw: String) {
        if (testingRoute != null) return
        testingRoute = raw
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.testHostRoute(raw) }
            testingRoute = null
            result.onSuccess { test ->
                remoteAccessProof = withContext(Dispatchers.IO) { repo.remoteAccessProof() }
                notice = when {
                    test.verified && test.privateNetwork -> Notice(
                        "Private network verified",
                        "${test.url} answered with the pinned certificate and accepted this phone. This is evidence remote access can work; it is not a guarantee forever.",
                        Tone.SUCCESS,
                    )
                    test.verified -> Notice(
                        "Route verified",
                        "${test.url} answered with the pinned certificate and accepted this phone. It is not classified as a private-network route.",
                        Tone.SUCCESS,
                    )
                    else -> Notice(
                        "Route did not answer",
                        test.detail ?: "No answer arrived from that route.",
                        Tone.WARNING,
                    )
                }
                Diagnostics.get(context).record(
                    "routes",
                    "route ${test.url} checked; verified=${test.verified}; privateNetwork=${test.privateNetwork}",
                    level = if (test.verified) "info" else "error",
                )
            }.onFailure { error ->
                val detail = (error as? HostFailure)
                    ?.let { "${it.detail} ${it.action}" }
                    ?: error.message ?: "The route could not be checked."
                notice = Notice("Route check failed", detail, Tone.WARNING)
            }
        }
    }

    /**
     * A screen's authenticated data call can discover a dead route before the
     * next scheduled probe. The last success is no longer a fact, so move out
     * of ONLINE immediately and then verify the real state.
     */
    fun reverifyConnectionAfterDataFailure() {
        if (host == null || connection != Connection.ONLINE) return
        connection = Connection.CHECKING
        checkConnection()
    }

    /** A network transition can invalidate every saved route; probe now, not later. */
    fun onNetworkChanged() {
        if (host == null) return
        connection = Connection.CHECKING
        checkConnection()
        if (!syncPaused) SyncWorker.requestNow(context)
    }

    fun connectionLabel(): String = when (connection) {
        Connection.ONLINE -> activeRouteKind?.let {
            "Connected · ${HostAddress.routeKindLabel(it)}"
        } ?: "Connected"
        Connection.CHECKING -> "Checking connection"
        Connection.OFFLINE -> "Not reachable"
        Connection.ACCESS_REFUSED -> "Access refused"
        Connection.CERTIFICATE_REFUSED -> "Certificate refused"
    }

    fun connectionExplanation(): String = when (connection) {
        Connection.ONLINE -> activeRouteKind?.let {
            when (it) {
                HostAddress.RouteKind.LOCAL_NETWORK ->
                    "Your phone is using a local-network route to the same pinned PC."
                HostAddress.RouteKind.PRIVATE_OVERLAY ->
                    "Your phone is using a private-network route to the same pinned PC."
                HostAddress.RouteKind.CUSTOM_ROUTE ->
                    "Your phone is using the custom route you configured for the same pinned PC."
                HostAddress.RouteKind.RELAY ->
                    "Your phone is reaching the same pinned PC through the relay."
            }
        } ?: "Your PC is reachable."
        Connection.CHECKING -> "Trying the saved routes to your PC."
        Connection.OFFLINE -> {
            val base = connectionFailure?.detail
                ?: "No saved route to your PC answered. Offline documents and drafts remain safe here."
            val recency = ContactRecency.label(lastConnectedAt, System.currentTimeMillis())
            if (recency == null || base.contains(recency)) base else "$base $recency"
        }
        Connection.ACCESS_REFUSED -> connectionFailure?.detail
            ?: "The PC refused this phone's pairing credential."
        Connection.CERTIFICATE_REFUSED -> connectionFailure?.detail
            ?: "The PC certificate does not match the pinned identity saved on this phone."
    }

    fun connectionAction(): String? = when (connection) {
        Connection.ONLINE, Connection.CHECKING -> null
        else -> connectionFailure?.action
    }


    /** Pairing evidence belongs to one host identity and must not leak into the next pairing. */
    fun clearConnectionEvidence() {
        lastConnectedAt = null
        prefs.edit().remove("last_connected_at").apply()
    }

    fun selectTab(next: Tab) {
        editing = null
        tab = next
        scope.launch { refreshCounts() }
    }

    fun openSyncDetails() {
        selectTab(Tab.SETTINGS)
        syncDetailsFocusGeneration++
    }

    fun rememberBrowseLocation(rootId: String?, path: String) {
        browseRootId = rootId
        browsePath = path
        prefs.edit()
            .putString("browse_root", rootId)
            .putString("browse_path", path)
            .apply()
    }


    fun refreshIncomingShares() {
        scope.launch {
            incomingShares = withContext(Dispatchers.IO) { repo.incomingShares() }
        }
    }

    fun hiddenIncomingShareBatches(): Set<String> = hiddenIncomingShareBatches

    fun hideIncomingShareBatch(batchId: String) {
        hiddenIncomingShareBatches = hiddenIncomingShareBatches + batchId
    }

    fun revealIncomingShareBatch(batchId: String) {
        hiddenIncomingShareBatches = hiddenIncomingShareBatches - batchId
    }

    fun shareHadNoFile() {
        notice = Notice(
            "Nothing was received",
            "Android did not include a file with that share. DocWorkspace does not guess text or links into documents.",
            Tone.WARNING,
        )
    }


    fun receiveBlockedShareAnyway() {
        val retry = blockedShareRetry ?: return
        blockedShareRetry = null
        receiveSharedFiles(retry.second, allowHandled = true)
    }

    fun dismissBlockedShareRetry() {
        blockedShareRetry = null
    }

    /**
     * Copying starts as soon as Android delivers the share, because the source
     * app's URI permission is temporary. The durable staged rows are only a
     * staging area; nothing becomes a PC operation until the user chooses where.
     */
    private fun finishIncomingSharePreparation(
        report: Repository.IncomingSharePrepareReport,
        uris: List<Uri>,
    ) {
        scope.launch {
            incomingShares = withContext(Dispatchers.IO) { repo.incomingShares() }
            if (report.alreadyHandled) {
                blockedShareRetry = report.batchId to uris
            } else {
                if (report.failed.isNotEmpty()) {
                    incomingShareProblem = report.failed.take(3).joinToString("\n") { "• ${it.name}: ${it.reason}" } +
                        if (report.failed.size > 3) "\n• ${report.failed.size - 3} more" else ""
                }
                if (report.prepared == 0 && report.failed.isNotEmpty()) {
                    notice = Notice(
                        "Nothing was received",
                        incomingShareProblem ?: "Android could not copy the shared files.",
                        Tone.WARNING,
                    )
                }
            }
            incomingSharePreparationJobs = (incomingSharePreparationJobs - 1).coerceAtLeast(0)
            incomingSharePreparing = incomingSharePreparationJobs > 0
            incomingShares = withContext(Dispatchers.IO) { repo.incomingShares() }
        }
    }

    /**
     * Copying starts as soon as Android delivers the share, because the source
     * app's URI permission is temporary. A foreground service owns that copy so
     * moving away from the app does not turn an ordinary large share into a
     * race with process reclamation. The durable staged rows are only a staging
     * area; nothing becomes a PC operation until the user chooses where.
     */
    fun receiveSharedFiles(uris: List<Uri>, allowHandled: Boolean = false) {
        if (uris.isEmpty()) return
        incomingSharePreparationJobs++
        incomingSharePreparing = true
        incomingShareProblem = null
        val serviceIntent = ShareCopyService.copyIntent(context, uris, allowHandled)
        val started = runCatching {
            ContextCompat.startForegroundService(context, serviceIntent)
        }.isSuccess
        if (!started) {
            // The service is protection, not the data mechanism itself. If the
            // system refuses to start it while the share activity is foreground,
            // copying in-process is still safer than dropping the user's bytes.
            scope.launch {
                val report = withContext(Dispatchers.IO) { repo.prepareIncomingShares(uris, allowHandled) }
                finishIncomingSharePreparation(report, uris)
            }
        }
    }

    fun queueIncomingShare(batchId: String, rootId: String, dirPath: String, rootName: String) {
        if (incomingShareBusy) return
        incomingShareBusy = true
        scope.launch {
            val report = withContext(Dispatchers.IO) { repo.queueIncomingShareBatch(batchId, rootId, dirPath) }
            incomingShareBusy = false
            incomingShares = withContext(Dispatchers.IO) { repo.incomingShares() }
            if (report.queued > 0) {
                hiddenIncomingShareBatches = hiddenIncomingShareBatches - batchId
                rememberBrowseLocation(rootId, dirPath)
                editing = null
                tab = Tab.BROWSE
                val keptText = if (report.kept.isEmpty()) {
                    ""
                } else {
                    "\n\nStill waiting for a different destination:\n" + report.kept.take(3).joinToString("\n") {
                        "• ${it.name}: ${it.reason}"
                    }
                }
                notice = Notice(
                    if (report.queued == 1) "Shared file saved on this phone" else "Shared files saved on this phone",
                    (if (report.queued == 1) {
                        "1 file is queued for $rootName"
                    } else {
                        "${report.queued} files are queued for $rootName"
                    }) + (if (dirPath.isBlank()) "" else " / $dirPath") +
                        ". Nothing is claimed as created until the PC confirms." + keptText,
                    if (report.kept.isEmpty()) Tone.INFO else Tone.WARNING,
                )
                refreshCounts()
                syncNow(announce = false)
            } else {
                notice = Notice(
                    "Nothing was queued",
                    report.kept.firstOrNull()?.reason ?: "Choose a destination for the shared files first.",
                    Tone.WARNING,
                )
            }
        }
    }

    fun discardIncomingShareBatch(batchId: String) {
        if (incomingShareBusy) return
        incomingShareBusy = true
        scope.launch {
            val discarded = withContext(Dispatchers.IO) { repo.discardIncomingShareBatch(batchId) }
            incomingShareBusy = false
            incomingShares = withContext(Dispatchers.IO) { repo.incomingShares() }
            hiddenIncomingShareBatches = hiddenIncomingShareBatches - batchId
            notice = Notice(
                "Shared copy discarded",
                if (discarded == 1) {
                    "The private copy on this phone was removed. No PC operation was created."
                } else {
                    "$discarded private copies on this phone were removed. No PC operations were created."
                },
                Tone.INFO,
            )
        }
    }

    fun openEditor(target: EditTarget) {
        viewing = null
        editing = target
    }

    fun openViewer(target: ViewerTarget) {
        editing = null
        viewing = target
    }

    fun closeViewer() {
        viewing = null
    }

    /**
     * The caret is part of the editing session, not just the buffer. It lives in
     * a small preference so a force-stop during a typing pause can still reopen
     * at the same place; the text itself lives in the durable journal.
     */
    fun editorSelection(fileId: String): Pair<Int, Int>? {
        val raw = prefs.getString("editor_cursor_$fileId", null) ?: return null
        val parts = raw.split(':')
        if (parts.size != 2) return null
        val start = parts[0].toIntOrNull() ?: return null
        val end = parts[1].toIntOrNull() ?: return null
        return start.coerceAtLeast(0) to end.coerceAtLeast(0)
    }

    fun rememberEditorSelection(fileId: String, start: Int, end: Int) {
        prefs.edit().putString("editor_cursor_$fileId", "$start:$end").apply()
    }

    fun closeEditor() {
        editing = null
        scope.launch { refreshCounts() }
    }

    /**
     * A journal write is the durable point at which autosync may be scheduled.
     * Keeping the debounce here instead of in the editor means leaving the
     * screen does not cancel the send. Generations replace cancellation: once a
     * push has started it must be allowed to reach a host-visible outcome, while
     * a newer keystroke only invalidates work that is still in its quiet delay.
     * If the older push is still in flight when the newer delay ends, this job
     * waits for the follow-up state instead of consuming the newer draft.
     */
    fun scheduleDraftAutosync(fileId: String) {
        if (!connected || syncPaused) return
        val generation = (draftAutosyncGenerations[fileId] ?: 0L) + 1L
        draftAutosyncGenerations[fileId] = generation
        scope.launch {
            try {
                while (true) {
                    delay(AutoSyncPolicy.IDLE_MS)
                    if (draftAutosyncGenerations[fileId] != generation) return@launch
                    if (!connected || syncPaused) return@launch
                    val state = withContext(Dispatchers.IO) { repo.stateFor(fileId) }
                    if (AutoSyncPolicy.isInFlight(state)) {
                        continue
                    }
                    if (!AutoSyncPolicy.shouldSend(connected, syncPaused, state)) {
                        return@launch
                    }
                    withContext(Dispatchers.IO) { repo.queueAndSync(fileId) }
                    lastSyncedAt = System.currentTimeMillis()
                    refreshWorkspaceCounts()
                    return@launch
                }
            } finally {
                if (draftAutosyncGenerations[fileId] == generation) {
                    draftAutosyncGenerations.remove(fileId)
                }
            }
        }
    }

    /**
     * Journal write that outlives the editor's composition, used when the app
     * goes to the background or the editor closes mid-sentence.
     */
    fun persistDraftInBackground(fileId: String, baseRev: Long, content: String) {
        scope.launch {
            withContext(Dispatchers.IO) { repo.saveDraft(fileId, baseRev, content) }
            scheduleDraftAutosync(fileId)
        }
    }

    /**
     * Push edits, then pull PC-side changes. [announce] is false for the quiet
     * sync triggered when a screen opens. [force] bypasses automatic retry
     * backoff; [manual] means a deliberate user tap, which may override paused sync.
     */
    fun syncNow(announce: Boolean = true, force: Boolean = false, manual: Boolean = false) {
        if (syncing || host == null) return
        if (syncPaused && !manual) {
            if (announce) {
                notice = Notice(
                    "Sync is paused",
                    "Turn automatic sync back on in Settings to send your edits.",
                    Tone.INFO,
                )
            }
            return
        }
        syncing = true
        scope.launch {
            val report = withContext(Dispatchers.IO) { repo.syncNow(force) }
            syncing = false
            lastSyncedAt = System.currentTimeMillis()
            refreshCounts()
            syncIssues = withContext(Dispatchers.IO) { repo.engine.issues() }
            when {
                // Only an unreachable PC is a connection fact. A rejected op or
                // an unconfirmed result says nothing about reachability, so it
                // must not switch the UI to "offline".
                report.waiting > 0 -> {
                    connection = Connection.OFFLINE
                    connectionFailure = HostFailure(
                        kind = FailureKind.OFFLINE,
                        title = "No route to your PC answered",
                        detail = "Sync could not reach the PC through the saved routes. Your edits remain saved on this phone.",
                        action = "Wake the PC or check the network, then sync again.",
                        canRetry = true,
                    )
                }
                report.unknown > 0 || report.failed > 0 -> Unit
                else -> {
                    connection = Connection.ONLINE
                    activeRoute = repo.currentRoute()
                    activeRouteKind = repo.currentRoute()?.let { route ->
                        HostAddress.routeKind(route, host?.let { HostAddress.decodeRouteMeta(it.routeMeta)[route] })
                    }
                    connectionFailure = null
                }
            }
            lastSyncSummary = report.message
            diagnostics.record(
                "sync",
                "sync finished: applied=${report.applied} pulled=${report.pulled} conflicts=${report.conflicts} failed=${report.failed} unknown=${report.unknown} waiting=${report.waiting}; ${report.message ?: "no message"}",
                level = if (report.failed > 0 || report.unknown > 0) "error" else "info",
            )
            if (announce) {
                // A sync with no new work is not "everything matches" while an
                // older conflict is still undecided. Say both facts separately:
                // the queue is clean, and the earlier decision is still waiting.
                val syncAttention = report.conflicts > 0 || report.failed > 0 ||
                    report.unknown > 0 || report.waiting > 0
                val conflictReminder = if (!syncAttention) {
                    SyncOutcome.conflictReminder(conflictCount)
                } else {
                    null
                }
                val baseMessage = report.message
                    ?: if (conflictReminder == null) {
                        "Everything on this phone matches the PC."
                    } else {
                        "This sync did not send or receive changes."
                    }
                notice = Notice(
                    title = when {
                        report.conflicts > 0 -> "A document needs your decision"
                        report.failed > 0 -> "Sync needs attention"
                        report.unknown > 0 -> "Could not confirm with your PC yet"
                        report.waiting > 0 -> "Waiting for your PC"
                        report.pulled > 0 -> "Updated from your PC"
                        report.applied > 0 -> "Saved to your PC"
                        conflictReminder != null -> "Decisions still waiting"
                        else -> "Up to date"
                    },
                    body = listOfNotNull(baseMessage, conflictReminder).joinToString(" "),
                    tone = when {
                        report.failed > 0 -> Tone.DANGER
                        report.conflicts > 0 || report.unknown > 0 || report.waiting > 0 -> Tone.WARNING
                        conflictReminder != null -> Tone.WARNING
                        report.pulled > 0 -> Tone.INFO
                        else -> Tone.SUCCESS
                    },
                    actionLabel = when {
                        conflictReminder != null -> "Review"
                        report.failed > 0 || report.unknown > 0 -> "Details"
                        else -> null
                    },
                    action = when {
                        conflictReminder != null -> {
                            { selectTab(Tab.CONFLICTS) }
                        }
                        report.failed > 0 || report.unknown > 0 -> {
                            { openSyncDetails() }
                        }
                        else -> null
                    },
                )
                // The confirmation the eyes may miss on a busy screen. Only for
                // a sync the person actually asked for, and only when something
                // changed: a background tick must never buzz.
                when {
                    report.failed > 0 || report.conflicts > 0 || conflictReminder != null -> DocHaptics.warning()
                    report.applied > 0 || report.pulled > 0 -> DocHaptics.success()
                    else -> Unit
                }
            }
        }
    }

    fun refreshSyncIssues() {
        scope.launch {
            syncIssues = withContext(Dispatchers.IO) { repo.engine.issues() }
        }
    }

    /**
     * Retry now — safe because every op keeps its original id. Work that gave up
     * after the bounded attempts is requeued first, except rows owned by an open
     * conflict, which need an explicit decision.
     */
    fun retrySync() {
        scope.launch {
            withContext(Dispatchers.IO) { repo.retryFailed() }
            syncNow(announce = true, force = true, manual = true)
        }
    }

    fun afterConflictChange() {
        scope.launch { refreshCounts() }
    }


    /** Local durable work can be cancelled inside a screen; the shell badge is part of the same fact. */
    fun refreshWorkspaceCounts() {
        scope.launch { refreshCounts() }
    }

    fun dismissNotice() {
        notice = null
    }

    /** Polite, short-lived confirmation that does not cover the workspace. */
    fun showTransient(text: String, tone: Tone = Tone.SUCCESS) {
        val id = System.nanoTime()
        transientNotice = TransientNotice(text, tone, id)
        scope.launch {
            delay(3_200)
            if (transientNotice?.id == id) transientNotice = null
        }
    }

    fun setNotice(
        title: String,
        body: String,
        tone: Tone = Tone.INFO,
        actionLabel: String? = null,
        action: (() -> Unit)? = null,
    ) {
        notice = Notice(title, body, tone, actionLabel, action)
    }
}
