package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.data.Repository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class OfflineGroup(val label: String, val hint: String) {
    ATTENTION("Needs your decision", "A change could not be applied automatically."),
    PENDING("Waiting for your PC", "Saved on this phone. Sent when the PC is reachable."),
    OFFLINE("Ready offline", "Downloaded in full and protected from cleanup."),
    CACHED("Cached copies", "Opened recently. Can be removed when space is needed."),
    /** The file is gone on the PC. Nothing is stuck; the copy here is just spare. */
    REMOVED("Gone from the PC", "Deleted on Windows. This copy is removed when space is needed."),
}

/**
 * What lives on this phone. Ordering follows what the user needs to know:
 * something stuck first, then work waiting to sync, then the documents that
 * are safely available, then plain caches.
 */
@Composable
fun OfflineScreen(controller: AppController) {
    val repo = controller.repo
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<CacheEntry>>(emptyList()) }
    var pending by remember { mutableStateOf<List<OutboxEntity>>(emptyList()) }
    var states by remember { mutableStateOf<Map<String, DocState>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Map<String, Float>>(emptyMap()) }
    var totalBytes by remember { mutableStateOf(0L) }

    suspend fun reload() {
        val stats = withContext(Dispatchers.IO) { repo.storageStats() }
        val ops = withContext(Dispatchers.IO) { repo.pendingOps() }
        val map = withContext(Dispatchers.IO) {
            stats.entries.associate { it.fileId to repo.stateFor(it.fileId) }
        }
        entries = stats.entries.sortedWith(
            compareByDescending<CacheEntry> { it.pinned }.thenByDescending { it.lastAccess },
        )
        totalBytes = stats.entries.sumOf { it.size }
        pending = ops
        states = map
        loading = false
    }

    LaunchedEffect(Unit) { reload() }
    LaunchedEffect(controller.lastSyncedAt) {
        if (controller.lastSyncedAt != null) reload()
    }

    fun setPinned(entry: CacheEntry, pin: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val result = if (pin) {
                progress = progress + (entry.fileId to 0f)
                val prepared = withContext(Dispatchers.IO) {
                    repo.download(
                        fileId = entry.fileId,
                        rootId = entry.rootId,
                        relPath = entry.relPath,
                        name = entry.name,
                        expectedSize = entry.size,
                        pin = true,
                        onProgress = { fraction ->
                            scope.launch { progress = progress + (entry.fileId to fraction) }
                        },
                    )
                }
                progress = progress - entry.fileId
                prepared
            } else {
                withContext(Dispatchers.IO) { repo.unpin(entry.fileId) }
                Repository.PrepareResult(true, null, false)
            }
            busy = false
            reload()
            controller.setNotice(
                when {
                    !result.success -> "Could not update"
                    pin -> "Kept offline"
                    else -> "Protection removed"
                },
                result.message
                    ?: if (pin) "${entry.name} is verified on this phone and will not be removed automatically."
                    else "${entry.name} can now be cleaned up when space is needed.",
                if (result.success) Tone.SUCCESS else Tone.DANGER,
            )
        }
    }

    fun retryUnknown() {
        if (busy) return
        busy = true
        scope.launch {
            val report = withContext(Dispatchers.IO) { repo.retryUnknown() }
            busy = false
            reload()
            controller.afterConflictChange()
            controller.setNotice(
                if (report.message == null) "Nothing to confirm" else "Checked with your PC",
                report.message ?: "Every change has a proven result.",
                if (report.message == null) Tone.INFO else Tone.WARNING,
            )
        }
    }

    fun groupOf(entry: CacheEntry): OfflineGroup = when (states[entry.fileId]) {
        DocState.CONFLICT, DocState.ERROR, DocState.UNKNOWN_OUTCOME ->
            OfflineGroup.ATTENTION
        DocState.DELETED -> OfflineGroup.REMOVED
        DocState.SAVED_LOCALLY, DocState.WAITING_TO_SYNC, DocState.SYNCING,
        DocState.HOST_COMMITTED_PENDING_RECONCILE -> OfflineGroup.PENDING
        else -> if (entry.pinned) OfflineGroup.OFFLINE else OfflineGroup.CACHED
    }

    val pinnedCount = entries.count { it.pinned }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            eyebrow = "On this phone",
            title = "Offline",
            subtitle = when {
                loading -> "Reading this phone…"
                entries.isEmpty() -> "Nothing kept on this phone yet"
                else -> "$pinnedCount ready · ${StoragePolicy.formatBytes(totalBytes)} on this phone"
            },
            trailing = {
                IconAction(
                    icon = DocIconKind.Sync,
                    label = "Sync now",
                    enabled = !controller.syncing && controller.host != null,
                    onClick = {
                        controller.syncNow()
                        scope.launch { reload() }
                    },
                )
            },
        )

        if (loading) {
            SkeletonRows(rows = 3)
            return@Column
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (pending.isNotEmpty()) {
                item(key = "pending-card") {
                    CardSurface(padding = 14) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(30.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(DocColors.WarningSoft),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    DocIcon(DocIconKind.Cloud, DocColors.Warning, size = 16.dp)
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (pending.size == 1) "1 change waiting for your PC"
                                        else "${pending.size} changes waiting for your PC",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = DocColors.Foreground,
                                    )
                                    Text(
                                        "Saved here first. Nothing is lost if the PC stays away.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = DocColors.Muted,
                                    )
                                }
                            }
                            if (pending.any { it.state == "UNKNOWN" }) {
                                Spacer(Modifier.height(10.dp))
                                Banner(
                                    title = "One result is unconfirmed",
                                    body = "The PC may or may not have received this change. Ask it what it recorded before making more edits.",
                                    tone = Tone.WARNING,
                                    actionLabel = if (busy) "Checking…" else "Ask the PC",
                                    onAction = { if (!busy) retryUnknown() },
                                )
                            }
                        }
                    }
                }
            }

            if (entries.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = DocIconKind.Cloud,
                        title = "Nothing kept offline",
                        body = "In Browse, tap Offline next to a document. It downloads in full, is verified against the PC's copy, and stays here without the network.",
                        actionLabel = "Browse documents",
                        onAction = { controller.selectTab(Tab.BROWSE) },
                    )
                }
                return@LazyColumn
            }

            OfflineGroup.values().forEach { group ->
                val rows = entries.filter { groupOf(it) == group }
                if (rows.isEmpty()) return@forEach
                item(key = "header-${group.name}") {
                    Column(Modifier.padding(start = 6.dp, top = 12.dp, bottom = 2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                group.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (group == OfflineGroup.ATTENTION) DocColors.Danger else DocColors.Muted,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "${rows.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = DocColors.Faint,
                            )
                        }
                        Text(
                            group.hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                        )
                    }
                }
                items(rows, key = { it.fileId }) { entry ->
                    OfflineRow(
                        entry = entry,
                        state = states[entry.fileId],
                        fraction = progress[entry.fileId],
                        busy = busy,
                        onOpen = {
                            controller.openEditor(
                                EditTarget(
                                    fileId = entry.fileId,
                                    name = entry.name,
                                    rootId = entry.rootId,
                                    relPath = entry.relPath,
                                    editable = true,
                                ),
                            )
                        },
                        onTogglePin = { setPinned(entry, !entry.pinned) },
                    )
                }
            }

            item(key = "footer") {
                Text(
                    "Documents you keep offline and any unsent edits are never removed by cleanup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun OfflineRow(
    entry: CacheEntry,
    state: DocState?,
    fraction: Float?,
    busy: Boolean,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
) {
    CardSurface(padding = 13) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (entry.pinned) DocColors.SuccessSoft else DocColors.Subtle),
                    contentAlignment = Alignment.Center,
                ) {
                    DocIcon(
                        if (entry.pinned) DocIconKind.Check else DocIconKind.Document,
                        if (entry.pinned) DocColors.Success else DocColors.Muted,
                        size = 16.dp,
                    )
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${StoragePolicy.formatBytes(entry.size)} · ${if (entry.pinned) "ready offline" else "cached"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Faint,
                    )
                }
                if (state != null) StatusPill(state)
            }

            if (fraction != null) {
                Spacer(Modifier.height(8.dp))
                ProgressLine(if (entry.pinned) "Preparing…" else "Downloading…", fraction)
            } else {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Open",
                        style = MaterialTheme.typography.labelMedium,
                        color = DocColors.Accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(DocColors.AccentSoft)
                            .pressable(label = "Open ${entry.name}", onClick = onOpen)
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (entry.pinned) "Remove protection" else "Keep offline",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (entry.pinned) DocColors.Muted else DocColors.Accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .pressable(
                                enabled = !busy,
                                label = if (entry.pinned) "Remove offline protection" else "Keep offline",
                                onClick = onTogglePin,
                            )
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}
