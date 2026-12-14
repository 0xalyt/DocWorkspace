package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.Capabilities
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.HomeAction
import com.docworkspace.app.core.HomeSignals
import com.docworkspace.app.core.HomeSummary
import com.docworkspace.app.core.HomeStatus
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.net.RootDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The first screen on every launch after pairing. It answers four questions in
 * order: is my PC here, is anything waiting, what was I working on, and where do
 * I go next. Everything shown is derived from the cache, outbox and conflicts.
 */
@Composable
fun HomeScreen(controller: AppController) {
    val repo = controller.repo
    val scope = rememberCoroutineScope()
    var roots by remember { mutableStateOf<List<RootDto>>(emptyList()) }
    var recents by remember { mutableStateOf<List<CacheEntry>>(emptyList()) }
    var recentStates by remember { mutableStateOf<Map<String, DocState>>(emptyMap()) }
    var pinnedCount by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        val loadedRoots = withContext(Dispatchers.IO) { repo.roots() }
        if (loadedRoots.isFailure) {
            loadError = "Could not read the folder list. Your saved work is untouched."
            loading = false
            return
        }
        val entries = withContext(Dispatchers.IO) { repo.recentDocuments(6) }
        val states = withContext(Dispatchers.IO) { repo.statesFor(entries.map { it.fileId }) }
        val pinned = withContext(Dispatchers.IO) { repo.pinnedCount() }
        roots = loadedRoots.getOrDefault(emptyList())
        recents = entries
        recentStates = states
        pinnedCount = pinned
        loadError = null
        loading = false
    }

    LaunchedEffect(Unit) { controller.refreshSyncIssues() }
    // Connection, sync time, pending and conflict counts often change together.
    // Waiting one frame settles the burst into one reload instead of four.
    LaunchedEffect(controller.lastSyncedAt, controller.connection, controller.pendingCount, controller.conflictCount) {
        delay(120)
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

    val failedIssues = controller.syncIssues.filter { it.state == "FAILED" || it.state == "UNKNOWN" }
    val lastLabel = controller.lastSyncedAt?.let {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it))
    }
    val status = HomeSummary.of(
        HomeSignals(
            checking = controller.connection == Connection.CHECKING && controller.lastSyncedAt == null,
            connected = controller.connected,
            pending = controller.pendingCount,
            conflicts = controller.conflictCount,
            failed = failedIssues.size,
            paused = controller.syncPaused,
            lastSyncLabel = lastLabel,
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
            subtitle = "${controller.host?.name ?: "Your PC"} · ${connectionLabel(controller.connection)}",
            trailing = {
                IconAction(
                    icon = DocIconKind.Sync,
                    label = if (controller.syncing) "Syncing" else "Sync now",
                    enabled = !controller.syncing && !controller.syncPaused,
                    container = true,
                    onClick = { controller.syncNow() },
                )
            },
        )

        Column(
            Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusCard(
                controller = controller,
                status = status,
                syncing = controller.syncing,
                onNavigate = { controller.selectTab(it) },
            )

            // Three zeroes are noise: the strip only earns its space when at
            // least one figure is real.
            val hasWork = pinnedCount > 0 || controller.pendingCount > 0 || controller.conflictCount > 0
            if (!loading && hasWork) {
                GlanceStrip(
                    items = listOf(
                        GlanceItem(
                            value = "$pinnedCount",
                            label = "Offline",
                            icon = DocIconKind.Cloud,
                            tint = DocColors.Faint,
                            onClick = { controller.selectTab(Tab.OFFLINE) },
                        ),
                        GlanceItem(
                            value = "${controller.pendingCount}",
                            label = "Syncing",
                            icon = DocIconKind.Sync,
                            tint = if (controller.pendingCount > 0) DocColors.Warning else DocColors.Faint,
                            onClick = { controller.selectTab(Tab.OFFLINE) },
                        ),
                        GlanceItem(
                            value = "${controller.conflictCount}",
                            label = "To review",
                            icon = DocIconKind.Alert,
                            tint = if (controller.conflictCount > 0) DocColors.Warning else DocColors.Faint,
                            onClick = { controller.selectTab(Tab.CONFLICTS) },
                        ),
                    ),
                )
            }

            if (loadError != null) {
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

            if (controller.conflictCount > 0 || failedIssues.isNotEmpty()) {
                SectionLabel("Needs you")
                CardSurface(padding = 0) {
                    Column {
                        if (controller.conflictCount > 0) {
                            AttentionRow(
                                icon = DocIconKind.Alert,
                                title = if (controller.conflictCount == 1) {
                                    "One document has two versions"
                                } else {
                                    "${controller.conflictCount} documents have two versions"
                                },
                                body = "Choose which version to keep. Both are safe until you decide.",
                                tone = Tone.WARNING,
                                action = "Review",
                                onClick = { controller.selectTab(Tab.CONFLICTS) },
                            )
                        }
                        failedIssues.take(2).forEachIndexed { index, issue ->
                            if (controller.conflictCount > 0 || index > 0) DividerLine(insetStart = 16)
                            AttentionRow(
                                icon = DocIconKind.Cloud,
                                title = issue.name,
                                body = issue.detail?.takeIf { it.isNotBlank() }
                                    ?: "This change is saved here but the PC has not confirmed it yet.",
                                tone = Tone.DANGER,
                                action = "Details",
                                onClick = { controller.selectTab(Tab.SETTINGS) },
                            )
                        }
                    }
                }
            }

            if (!loading && roots.isEmpty()) {
                SetupFolderCard(
                    onRefresh = {
                        scope.launch {
                            controller.checkConnection()
                            controller.syncNow()
                            reload()
                        }
                    },
                    onOpenFiles = { controller.selectTab(Tab.BROWSE) },
                )
            }

            if (loading || recents.isNotEmpty()) SectionLabel("Continue")
            if (loading) {
                CardSurface(padding = 18) {
                    Text(
                        "Looking for recently opened documents…",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                }
            } else if (recents.isEmpty()) {
                // One row, one destination. A second big button here competed
                // with the one in the state card above.
                CardSurface(padding = 16, onClick = { controller.selectTab(Tab.BROWSE) }) {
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
                CardSurface(padding = 0) {
                    Column {
                        recents.forEachIndexed { index, entry ->
                            if (index > 0) DividerLine(insetStart = 58)
                            RecentRow(
                                entry = entry,
                                rootName = roots.find { it.rootId == entry.rootId }?.name,
                                state = recentStates[entry.fileId],
                                onClick = { openRecent(entry) },
                            )
                        }
                    }
                }
                QuietButton(
                    "All files",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { controller.selectTab(Tab.BROWSE) },
                )
            }

            if (pinnedCount > 0) {
                NavigationRow(
                    icon = DocIconKind.Cloud,
                    title = if (pinnedCount == 1) "One document ready offline"
                    else "$pinnedCount documents ready offline",
                    body = "Available without your PC.",
                    onClick = { controller.selectTab(Tab.OFFLINE) },
                )
            }

            if (roots.isNotEmpty()) {
                val documents = roots.sumOf { it.fileCount }
                NavigationRow(
                    icon = DocIconKind.Folder,
                    title = "Your workspace",
                    body = "${roots.size} shared ${if (roots.size == 1) "folder" else "folders"} · " +
                        "$documents ${if (documents == 1L) "document" else "documents"}",
                    onClick = { controller.selectTab(Tab.BROWSE) },
                )
            }

            Spacer(Modifier.height(6.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                DocIcon(DocIconKind.Shield, DocColors.Faint, size = 14.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Your PC is the original. This phone keeps copies and edits until the PC confirms them. " +
                        "No account and no cloud.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                )
            }
            Spacer(Modifier.height(10.dp))
        }
        }
    }
}

private fun connectionLabel(connection: Connection): String = when (connection) {
    Connection.ONLINE -> "connected"
    Connection.CHECKING -> "checking connection"
    Connection.OFFLINE -> "not reachable"
}

@Composable
private fun StatusCard(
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
    CardSurface(elevated = true, padding = 18, glow = dot) {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(dot)
                Spacer(Modifier.width(9.dp))
                Text(
                    status.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = DocColors.Foreground,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                status.body,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
            )
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val primaryLabel = when (status.action) {
                    HomeAction.REVIEW -> "Review"
                    HomeAction.SETTINGS -> "Sync details"
                    HomeAction.SYNC -> if (syncing) "Syncing…" else "Sync now"
                    HomeAction.RECONNECT -> "Try again"
                    null -> null
                }
                // The state is the headline. The action is a pill that hugs its
                // words, so the card never becomes a black bar with a sentence
                // above it.
                if (primaryLabel != null) {
                    PrimaryButton(
                        text = primaryLabel,
                        enabled = !(status.action == HomeAction.SYNC && syncing),
                        onClick = {
                            when (status.action) {
                                HomeAction.REVIEW -> onNavigate(Tab.CONFLICTS)
                                HomeAction.SETTINGS -> onNavigate(Tab.SETTINGS)
                                HomeAction.SYNC -> controller.syncNow()
                                HomeAction.RECONNECT -> controller.checkConnection()
                                null -> onNavigate(Tab.BROWSE)
                            }
                        },
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "Open Files",
                    style = MaterialTheme.typography.labelLarge,
                    color = DocColors.Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(DocRadii.sm))
                        .pressable(label = "Open Files") { onNavigate(Tab.BROWSE) }
                        .padding(start = 8.dp, end = 2.dp, top = 10.dp, bottom = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun SetupFolderCard(onRefresh: () -> Unit, onOpenFiles: () -> Unit) {
    CardSurface(padding = 16) {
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
                PrimaryButton("I've shared a folder", modifier = Modifier.weight(1f), onClick = onRefresh)
                QuietButton("Open Files", onClick = onOpenFiles)
            }
        }
    }
}

@Composable
private fun RecentRow(
    entry: CacheEntry,
    rootName: String?,
    state: DocState?,
    onClick: () -> Unit,
) {
    // A single-file share is named after its file, so the share name must not
    // repeat the title on the line below it.
    val parent = when {
        rootName != null && rootName != entry.name -> rootName
        rootName != null -> "Shared file on its own"
        else -> entry.relPath.substringBeforeLast('/', "").ifBlank { "Shared folder" }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Open ${entry.name}" }
            .pressable(label = "Open ${entry.name}", onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val capability = Capabilities.forName(entry.name)
        val (glyph, glyphTint, glyphBg) = when (capability) {
            "pdf" -> Triple(DocIconKind.Pdf, DocColors.Danger, DocColors.DangerSoft)
            "image" -> Triple(DocIconKind.Image, DocColors.Success, DocColors.SuccessSoft)
            "json", "xml" -> Triple(DocIconKind.Code, DocColors.Info, DocColors.InfoSoft)
            else -> Triple(fileIcon(capability), DocColors.Muted, DocColors.Subtle)
        }
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(DocRadii.sm))
                .background(glyphBg),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(glyph, glyphTint, size = 16.dp, strokeWidth = 1.8f)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                style = MaterialTheme.typography.bodyMedium,
                color = DocColors.Foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(1.dp))
            Text(
                parent,
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (state != null) StatusPill(state)
    }
}

@Composable
private fun NavigationRow(
    icon: DocIconKind,
    title: String,
    body: String,
    onClick: () -> Unit,
) {
    CardSurface(padding = 14, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(DocColors.Subtle),
                contentAlignment = Alignment.Center,
            ) {
                DocIcon(icon, DocColors.Muted, size = 16.dp)
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = DocColors.Foreground)
                Spacer(Modifier.height(1.dp))
                Text(body, style = MaterialTheme.typography.labelSmall, color = DocColors.Muted)
            }
            DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 16.dp)
        }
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

