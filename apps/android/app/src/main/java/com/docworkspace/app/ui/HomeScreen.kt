package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import com.docworkspace.app.R
import com.docworkspace.app.core.Capabilities
import com.docworkspace.app.core.CountFormat
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.DocumentStateResolver
import com.docworkspace.app.core.HomeAction
import com.docworkspace.app.core.HomeAttentionPolicy
import com.docworkspace.app.core.HomeRootResolver
import com.docworkspace.app.core.HomeRootsState
import com.docworkspace.app.core.HomeSignals
import com.docworkspace.app.core.HomeSummary
import com.docworkspace.app.core.HomeStatus
import com.docworkspace.app.core.SyncIssueCopy
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.net.RootDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The first screen on every launch after pairing. It answers four questions in
 * order: is my PC here, is anything waiting, what was I working on, and where do
 * I go next. Four recents are enough to continue; more would push the workspace
 * itself below the fold on a phone. Everything shown is derived from the cache,
 * outbox and conflicts.
 */
@Composable
fun HomeScreen(controller: AppController) {
    val repo = controller.repo
    val scope = rememberCoroutineScope()
    var roots by remember { mutableStateOf<List<RootDto>>(emptyList()) }
    var rootsState by remember { mutableStateOf(HomeRootsState.UNAVAILABLE) }
    var recents by remember { mutableStateOf<List<CacheEntry>>(emptyList()) }
    var pcRecents by remember { mutableStateOf<List<com.docworkspace.app.net.RecentFileDto>>(emptyList()) }
    var recentStates by remember { mutableStateOf<Map<String, DocState>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val reloadGeneration = remember { java.util.concurrent.atomic.AtomicInteger() }

    suspend fun reload() {
        val generation = reloadGeneration.incrementAndGet()
        // Local continuation is useful before any network route answers. Show
        // the last confirmed shares and recent verified copies first, then
        // replace only the share evidence when the live PC answer arrives.
        val (cachedShares, entries) = coroutineScope {
            val sharesDeferred = async(Dispatchers.IO) { repo.cachedShares() }
            val entriesDeferred = async(Dispatchers.IO) { repo.recentDocuments(4) }
            sharesDeferred.await() to entriesDeferred.await()
        }
        val cachedResolution = HomeRootResolver.resolve(live = null, cached = cachedShares)
        val states = withContext(Dispatchers.IO) {
            repo.statesFor(entries.map { it.fileId }, entryEvidence = entries)
        }
        // A newer refresh must not throw away the first useful local paint.
        // Startup changes connection/count state in quick succession; without
        // this, each superseded reload can leave the continuation skeleton up
        // even though the phone already had verified local rows to show.
        if (generation != reloadGeneration.get() && !loading) return
        roots = cachedResolution.roots
        rootsState = cachedResolution.state
        recents = entries
        recentStates = states
        loading = false

        val loadedRoots = withContext(Dispatchers.IO) { repo.roots() }
        if (generation != reloadGeneration.get()) return
        val rootResolution = HomeRootResolver.resolve(
            live = loadedRoots.getOrNull(),
            cached = cachedShares,
        )
        roots = rootResolution.roots
        rootsState = rootResolution.state
        loadError = if (loadedRoots.isFailure) {
            // A data call can discover a dead route before the periodic probe
            // does. Ask the controller for a real probe instead of leaving the
            // header frozen at the last successful connection state.
            controller.reverifyConnectionAfterDataFailure()
            "Could not read the live folder list. Your saved work is untouched."
        } else {
            null
        }

        // The living surface: what changed on the PC lately. Continue shows
        // what you opened here; the PC strip shows what moved there. Both
        // belong whenever both exist — the display layer deduplicates.
        val pcRecentList = repo.pcRecents(8)
        if (generation == reloadGeneration.get() && pcRecentList != null) {
            pcRecents = pcRecentList
        }
    }

    LaunchedEffect(Unit) { controller.refreshSyncIssues() }
    // Connection, sync time, pending and conflict counts often change together.
    // The first load must start immediately; only later bursts wait one frame
    // so several state updates settle into one reload.
    var firstReload by remember { mutableStateOf(true) }
    LaunchedEffect(controller.lastSyncedAt, controller.connection, controller.pendingCount, controller.conflictCount) {
        if (firstReload) {
            firstReload = false
        } else {
            delay(120)
        }
        reload()
    }

    fun openRecent(entry: CacheEntry) {
        val capability = Capabilities.forName(entry.name)
        val root = roots.find { it.rootId == entry.rootId }
        val editable = (root?.canEdit ?: false) &&
            Capabilities.canEditInApp(capability, entry.size)
        if (editable) {
            controller.openEditor(
                EditTarget(
                    fileId = entry.fileId,
                    name = entry.name,
                    rootId = entry.rootId,
                    relPath = entry.relPath,
                    editable = true,
                    capability = capability,
                ),
            )
        } else if (Capabilities.canViewInApp(capability) && java.io.File(entry.localPath).isFile) {
            controller.openViewer(
                ViewerTarget(
                    fileId = entry.fileId,
                    name = entry.name,
                    rootId = entry.rootId,
                    relPath = entry.relPath,
                    capability = capability,
                    size = entry.size,
                    rev = entry.rev,
                ),
            )
        } else {
            controller.selectTab(Tab.BROWSE)
            controller.setNotice(
                "Open it from Files",
                if (root == null) {
                    "That folder is no longer shared with this phone, so its cached copy cannot be edited here."
                } else {
                    "This document is best opened from Files, where its viewer and share options are available."
                },
                Tone.INFO,
            )
        }
    }

    val failedIssues = controller.syncIssues.filter {
        HomeAttentionPolicy.isIndependentFailure(it.state, it.detail)
    }
    val lastLabel = controller.lastSyncedAt?.let {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it))
    }
    val status = HomeSummary.of(
        HomeSignals(
            checking = controller.connection == Connection.CHECKING,
            connected = controller.connected,
            pending = controller.pendingCount,
            conflicts = controller.conflictCount,
            failed = failedIssues.size,
            paused = controller.syncPaused,
            lastSyncLabel = lastLabel,
            accessRefused = controller.connection == Connection.ACCESS_REFUSED,
            certificateRefused = controller.connection == Connection.CERTIFICATE_REFUSED,
        ),
    )

    Box(Modifier.fillMaxSize()) {
        AmbientBackdrop()
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
        ScreenHeader(
            eyebrow = "DocWorkspace",
            title = "Your workspace",
            leading = {
                Image(
                    painter = painterResource(R.drawable.ic_brand_mark),
                    contentDescription = null,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp)),
                )
            },
            subtitle = "${controller.host?.name ?: "Your PC"} · ${controller.connectionLabel()}",
            trailing = {
                IconAction(
                    icon = DocIconKind.Sync,
                    label = if (controller.syncing) "Syncing" else "Sync now",
                    enabled = !controller.syncing && !controller.syncPaused,
                    container = true,
                    onClick = { controller.syncNow(force = true, manual = true) },
                )
            },
        )

        Column(
            Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HomeStatusLine(
                controller = controller,
                status = status,
                syncing = controller.syncing,
                onNavigate = { controller.selectTab(it) },
            )

            if (loadError != null && controller.connected) {
                Banner(
                    title = "Could not refresh Home",
                    body = loadError!!,
                    tone = Tone.WARNING,
                    actionLabel = "Try again",
                    onAction = {
                        loadError = null
                        loading = true
                        scope.launch { reload() }
                    },
                )
            }

            // The status line already owns the one conflict decision and its
            // Review action. Repeating that aggregate—and then repeating each
            // conflict marker again as a failure—made one fact look like three
            // separate problems. This section is only for independent sync
            // failures the headline does not already represent.
            if (failedIssues.isNotEmpty()) {
                SectionLabel("Needs you")
                CardSurface(padding = 0, flat = true) {
                    Column {
                        failedIssues.take(2).forEachIndexed { index, issue ->
                            if (index > 0) DividerLine(insetStart = 16)
                            AttentionRow(
                                icon = DocIconKind.Cloud,
                                title = issue.name,
                                body = SyncIssueCopy.userDetail(issue.detail),
                                tone = Tone.DANGER,
                                action = if (controller.syncing) "Working…" else "Retry",
                                onClick = { controller.retrySync() },
                            )
                        }
                    }
                }
            }

            if (!loading && rootsState == HomeRootsState.LIVE && roots.isEmpty()) {
                SetupFolderCard(
                    onRefresh = {
                        scope.launch {
                            controller.checkConnection()
                            controller.syncNow(force = true, manual = true)
                            reload()
                        }
                    },
                    onOpenFiles = { controller.selectTab(Tab.BROWSE) },
                )
            }

            val openPcRecent: (com.docworkspace.app.net.RecentFileDto) -> Unit = openPcRecent@{ file ->
                val capability = Capabilities.forName(file.name)
                val root = roots.find { it.rootId == file.rootId }
                val editable = (root?.canEdit ?: false) &&
                    Capabilities.canEditInApp(capability, file.size)
                if (capability in com.docworkspace.app.net.EntryDto.TEXT_CAPABILITIES) {
                    // Editing needs the bytes on the phone. Browse has always
                    // downloaded before opening; a card on Home must keep the
                    // same promise instead of dead-ending at "Not on this phone".
                    scope.launch {
                        val existing = withContext(Dispatchers.IO) { repo.cached(file.fileId) }
                        val usable = existing != null && java.io.File(existing.localPath).isFile
                        val ready = if (usable) true else {
                            val result = withContext(Dispatchers.IO) {
                                repo.download(
                                    fileId = file.fileId,
                                    rootId = file.rootId,
                                    relPath = file.relPath,
                                    name = file.name,
                                    expectedSize = file.size,
                                    pin = false,
                                    onProgress = {},
                                )
                            }
                            if (!result.success) {
                                controller.setNotice(
                                    "Could not open",
                                    result.message ?: "The document could not be downloaded.",
                                    Tone.DANGER,
                                )
                            }
                            result.success
                        }
                        if (ready) {
                            controller.openEditor(
                                EditTarget(
                                    fileId = file.fileId,
                                    name = file.name,
                                    rootId = file.rootId,
                                    relPath = file.relPath,
                                    editable = editable,
                                    capability = capability,
                                ),
                            )
                        }
                    }
                } else {
                    controller.openViewer(
                        ViewerTarget(
                            fileId = file.fileId,
                            name = file.name,
                            rootId = file.rootId,
                            relPath = file.relPath,
                            capability = capability,
                            size = file.size,
                            rev = file.rev,
                        ),
                    )
                }
            }

            // What changed on the PC is part of the home whenever it exists —
            // a screen that is half void while the workspace moves behind it
            // is not a workspace. Files already in Continue are not repeated.
            val pcOnlyRecents = pcRecents.filter { pc -> recents.none { it.fileId == pc.fileId } }
            if (loading || recents.isNotEmpty()) {
                SectionLabel("Continue")
            } else if (pcOnlyRecents.isNotEmpty()) {
                SectionLabel("From your PC")
            }
            if (loading) {
                CardSurface(padding = 0, flat = true) {
                    HomeRecentSkeleton()
                }
            } else if (recents.isEmpty() && pcOnlyRecents.isNotEmpty()) {
                androidx.compose.foundation.lazy.LazyRow(
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(pcOnlyRecents.size, key = { pcOnlyRecents[it].fileId }) { index ->
                        val file = pcOnlyRecents[index]
                        PcRecentCard(
                            file = file,
                            repo = repo,
                            onClick = { openPcRecent(file) },
                        )
                    }
                }
            } else if (recents.isEmpty()) {
                // One row, one destination. A second big button here competed
                // with the one in the state card above.
                CardSurface(padding = 16, flat = true, onClick = { controller.selectTab(Tab.BROWSE) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(DocRadii.sm))
                                .background(DocColors.Subtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            DocIcon(DocIconKind.Folder, DocColors.Muted, size = 16.dp)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Nothing open yet",
                                style = MaterialTheme.typography.titleMedium,
                                color = DocColors.Foreground,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "Documents you open appear here, so you can pick up where you stopped.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                        }
                        DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 16.dp)
                    }
                }
            } else {
                // Continue is visual because memory is visual: a face is found
                // faster than a line of text. The strip scrolls sideways; the
                // facts that used to crowd each row belong to Files, not here.
                androidx.compose.foundation.lazy.LazyRow(
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(recents.size, key = { recents[it].fileId }) { index ->
                        val entry = recents[index]
                        RecentCard(
                            entry = entry,
                            repo = repo,
                            state = recentStates[entry.fileId],
                            onClick = { openRecent(entry) },
                        )
                    }
                }
            }

            if (!loading && recents.isNotEmpty() && pcOnlyRecents.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                SectionLabel("From your PC")
                androidx.compose.foundation.lazy.LazyRow(
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(pcOnlyRecents.size, key = { pcOnlyRecents[it].fileId }) { index ->
                        val file = pcOnlyRecents[index]
                        PcRecentCard(
                            file = file,
                            repo = repo,
                            onClick = { openPcRecent(file) },
                        )
                    }
                }
            }

            SectionLabel("Workspace")
            if (loading) {
                CardSurface(padding = 0, flat = true) {
                    HomeWorkspaceSkeleton()
                }
            } else {
                WorkspaceAccessPanel(
                    roots = roots,
                    rootsState = rootsState,
                    pinnedCount = controller.offlineCount,
                    pendingCount = controller.pendingCount,
                    onOpenFiles = { controller.selectTab(Tab.BROWSE) },
                    onOpenOffline = { controller.selectTab(Tab.OFFLINE) },
                )
            }

            Spacer(Modifier.height(10.dp))
        }
        }
    }
}

@Composable
private fun HomeRecentSkeleton(rows: Int = 4) {
    Column {
        repeat(rows) { index ->
            if (index > 0) DividerLine(insetStart = 58)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(DocRadii.sm))
                        .background(DocColors.Subtle),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    SkeletonBlock(height = 11, widthFraction = if (index % 2 == 0) 0.58f else 0.44f)
                    SkeletonBlock(height = 9, widthFraction = 0.32f)
                }
            }
        }
    }
}

@Composable
private fun HomeWorkspaceSkeleton() {
    Column {
        repeat(2) { index ->
            if (index > 0) DividerLine(insetStart = 58)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(DocColors.Subtle),
                )
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    SkeletonBlock(height = 11, widthFraction = if (index == 0) 0.34f else 0.42f)
                    SkeletonBlock(height = 9, widthFraction = 0.55f)
                }
                Box(
                    Modifier
                        .size(14.dp)
                        .clip(RoundedCornerShape(DocRadii.pill))
                        .background(DocColors.Subtle),
                )
            }
        }
    }
}

@Composable
private fun HomeStatusLine(
    controller: AppController,
    status: HomeStatus,
    syncing: Boolean,
    onNavigate: (Tab) -> Unit,
) {
    val dot = when (status.tone) {
        Tone.SUCCESS -> DocColors.Success
        Tone.WARNING -> DocColors.Warning
        Tone.DANGER -> DocColors.Danger
        Tone.INFO -> DocColors.Accent
        Tone.MUTED -> DocColors.Faint
    }
    // The most important state on Home is a line of fact, not a card asking to
    // be noticed. Space, the serif page title and one action carry hierarchy;
    // a box around the status would make every state feel equally urgent.
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        val primaryLabel = when (status.action) {
            HomeAction.REVIEW -> "Review"
            HomeAction.SETTINGS -> "Sync details"
            HomeAction.SYNC -> if (syncing) "Syncing…" else "Sync now"
            HomeAction.RECONNECT -> "Try again"
            null -> null
        }
        val runAction = {
            when (status.action) {
                HomeAction.REVIEW -> onNavigate(Tab.CONFLICTS)
                HomeAction.SETTINGS -> onNavigate(Tab.SETTINGS)
                HomeAction.SYNC -> controller.syncNow(force = true, manual = true)
                HomeAction.RECONNECT -> controller.checkConnection()
                null -> onNavigate(Tab.BROWSE)
            }
        }
        // Keep the first row at touch-target height whether or not a state has
        // an action. Putting a normal-width action inline removes the 60dp
        // vertical jump that used to happen when checking became unreachable.
        val inlineAction = LocalConfiguration.current.fontScale < 1.3f
        Row(
            Modifier.heightIn(min = TouchTarget),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(dot)
            Spacer(Modifier.width(9.dp))
            Text(
                status.title,
                style = MaterialTheme.typography.titleLarge,
                color = DocColors.Foreground,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (inlineAction && primaryLabel != null) {
                QuietButton(
                    text = primaryLabel,
                    enabled = !(status.action == HomeAction.SYNC && syncing),
                    onClick = runAction,
                )
            }
        }
        if (status.body.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                status.body,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
                modifier = Modifier.padding(start = 17.dp),
                minLines = 2,
            )
        }
        if (!inlineAction && primaryLabel != null) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.padding(start = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrimaryButton(
                    text = primaryLabel,
                    enabled = !(status.action == HomeAction.SYNC && syncing),
                    onClick = runAction,
                )
                Spacer(Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(12.dp))
        DividerLine()
    }
}

@Composable
private fun SetupFolderCard(onRefresh: () -> Unit, onOpenFiles: () -> Unit) {
    CardSurface(padding = 16, flat = true) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(DocColors.Subtle),
                    contentAlignment = Alignment.Center,
                ) {
                    DocIcon(DocIconKind.Folder, DocColors.Muted, size = 15.dp)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    "Share a folder on your PC",
                    style = MaterialTheme.typography.titleMedium,
                    color = DocColors.Foreground,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Nothing is shared yet. On the PC, open DocWorkspace → Files → Share a folder. " +
                    "This phone only sees the folders you add there.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("Check again", onClick = onRefresh)
                QuietButton("Open Files", onClick = onOpenFiles)
            }
        }
    }
}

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

@Composable
private fun RecentCard(
    entry: CacheEntry,
    repo: com.docworkspace.app.data.Repository,
    state: DocState?,
    onClick: () -> Unit,
) {
    val capability = Capabilities.forName(entry.name)
    val thumb = rememberImageThumb(
        fileId = entry.fileId,
        rev = entry.rev,
        isImage = capability == "image",
        missing = entry.hostDeleted,
        repo = repo,
        edge = 384,
    )
    val face = fileTypeFace(entry.name, capability, isDir = false)
    val dark = (0.2126f * DocColors.Background.red + 0.7152f * DocColors.Background.green + 0.0722f * DocColors.Background.blue) < 0.35f
    Column(
        Modifier
            .width(118.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics { contentDescription = recentRowDescription(entry, null, state) }
            .pressable(label = "Open ${entry.name}", onClick = onClick)
            .padding(bottom = 4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (thumb != null) DocColors.Subtle
                    else androidx.compose.ui.graphics.Color(if (dark) face.darkBg else face.lightBg),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                DocIcon(
                    kind = fileIcon(capability),
                    tint = androidx.compose.ui.graphics.Color(if (dark) face.darkFg else face.lightFg),
                    size = 40.dp,
                    strokeWidth = 1.35f,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            breakingName(entry.name),
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Foreground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // Same rule as Browse: a cache hit is an implementation detail, not a
        // state of the document. Only states the person chose or must act on
        // earn a pill.
        if (state != null &&
            state != DocState.CACHED &&
            state != DocState.OFFLINE_PREPARED &&
            state != DocState.RECONCILED_WITH_HOST
        ) {
            Spacer(Modifier.height(3.dp))
            StatusPill(state)
        }
    }
}

@Composable
private fun PcRecentCard(
    file: com.docworkspace.app.net.RecentFileDto,
    repo: com.docworkspace.app.data.Repository,
    onClick: () -> Unit,
) {
    val capability = Capabilities.forName(file.name)
    val thumb = rememberImageThumb(
        fileId = file.fileId,
        rev = file.rev,
        isImage = capability == "image",
        missing = false,
        repo = repo,
        edge = 384,
    )
    val face = fileTypeFace(file.name, capability, isDir = false)
    val dark = (0.2126f * DocColors.Background.red + 0.7152f * DocColors.Background.green + 0.0722f * DocColors.Background.blue) < 0.35f
    Column(
        Modifier
            .width(118.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics { contentDescription = "${file.name}, recently changed on your PC" }
            .pressable(label = "Open ${file.name}", onClick = onClick)
            .padding(bottom = 4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (thumb != null) DocColors.Subtle
                    else androidx.compose.ui.graphics.Color(if (dark) face.darkBg else face.lightBg),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                DocIcon(
                    kind = fileIcon(capability),
                    tint = androidx.compose.ui.graphics.Color(if (dark) face.darkFg else face.lightFg),
                    size = 40.dp,
                    strokeWidth = 1.35f,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            breakingName(file.name),
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Foreground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun countLabel(count: Long, singular: String, plural: String = singular + "s"): String =
    if (count == 1L) "1 $singular" else "${CountFormat.grouped(count)} $plural"

@Composable
private fun WorkspaceAccessPanel(
    roots: List<RootDto>,
    rootsState: HomeRootsState,
    pinnedCount: Int,
    pendingCount: Int,
    onOpenFiles: () -> Unit,
    onOpenOffline: () -> Unit,
) {
    val sharedLabel = countLabel(roots.size.toLong(), "shared folder")
    val documents = roots.sumOf { it.fileCount }
    val filesBody = when {
        rootsState == HomeRootsState.UNAVAILABLE ->
            "The live folder list is unavailable. Cached copies still open here."
        roots.isEmpty() -> "No shared folders confirmed yet."
        rootsState == HomeRootsState.CACHED ->
            "$sharedLabel · last confirmed on this phone"
        else -> "$sharedLabel · ${countLabel(documents, "document")}"
    }
    val offlineFacts = mutableListOf<String>()
    if (pinnedCount > 0) offlineFacts += countLabel(pinnedCount.toLong(), "file ready offline", "files ready offline")
    if (pendingCount > 0) offlineFacts += "${CountFormat.grouped(pendingCount.toLong())} not yet confirmed"
    val offlineBody = if (offlineFacts.isEmpty()) {
        "Nothing protected from cleanup yet."
    } else {
        offlineFacts.joinToString(" · ")
    }

    CardSurface(padding = 0, flat = true) {
        Column {
            WorkspaceRow(
                icon = DocIconKind.Folder,
                title = "Files",
                body = filesBody,
                onClick = onOpenFiles,
            )
            DividerLine(insetStart = 58)
            WorkspaceRow(
                icon = DocIconKind.Cloud,
                title = "Offline copies",
                body = offlineBody,
                onClick = onOpenOffline,
            )
        }
    }
}

@Composable
private fun WorkspaceRow(
    icon: DocIconKind,
    title: String,
    body: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .semantics { contentDescription = workspaceRowDescription(title, body) }
            .pressable(label = "Open $title", onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(icon, DocColors.Muted, size = 18.dp)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = DocColors.Foreground)
            Spacer(Modifier.height(1.dp))
            Text(
                body,
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 16.dp)
    }
}

@Composable
private fun AttentionRow(
    icon: DocIconKind,
    title: String,
    body: String,
    tone: Tone,
    action: String,
    onClick: () -> Unit,
) {
    val fg = when (tone) {
        Tone.DANGER -> DocColors.Danger
        Tone.WARNING -> DocColors.Warning
        else -> DocColors.Accent
    }
    Row(
        Modifier
            .fillMaxWidth()
            .semantics { contentDescription = attentionRowDescription(title, body, action) }
            .pressable(label = "$action $title", onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (tone == Tone.DANGER) DocColors.DangerSoft else DocColors.WarningSoft),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(icon, fg, size = 16.dp)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = DocColors.Foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = DocColors.Muted, maxLines = 2)
        }
        Spacer(Modifier.width(8.dp))
        Text(action, style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

