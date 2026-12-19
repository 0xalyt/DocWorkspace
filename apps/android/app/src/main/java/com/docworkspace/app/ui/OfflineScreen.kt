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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.Capabilities
import com.docworkspace.app.core.CopyIntegrity
import com.docworkspace.app.core.CountFormat
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.OfflineIntegrity
import com.docworkspace.app.core.OfflineSearch
import com.docworkspace.app.core.OfflineSummary
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.data.Repository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class IntegrityScan(
    val byFileId: Map<String, OfflineIntegrity>,
    val presentBytes: Long,
    val actualBytesByFileId: Map<String, Long>,
)

private data class DeepIntegrity(
    val result: OfflineIntegrity,
    val localSha256: String,
)

private data class CopyVerificationScan(
    val damaged: Map<String, DeepIntegrity>,
    val checked: Int,
    val withoutChecksum: Int,
    val alreadyDamaged: Int,
)

private enum class OfflineGroup(val label: String, val hint: String) {
    ATTENTION("Copies needing attention", "A copy or change cannot be trusted yet."),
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
    var integrity by remember { mutableStateOf<Map<String, OfflineIntegrity>>(emptyMap()) }
    var integrityBytes by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var totalBytes by remember { mutableStateOf(0L) }
    var query by rememberSaveable { mutableStateOf("") }
    var contentHits by remember { mutableStateOf<List<Repository.OfflineContentHit>>(emptyList()) }
    var unindexedCount by remember { mutableStateOf(0) }
    LaunchedEffect(query) {
        val text = query.trim()
        if (text.isEmpty()) {
            contentHits = emptyList()
            unindexedCount = 0
        } else {
            kotlinx.coroutines.delay(250)
            contentHits = repo.searchOfflineContent(text)
            unindexedCount = repo.unindexedCopyCount()
        }
    }
    var deepIntegrity by remember { mutableStateOf<Map<String, DeepIntegrity>>(emptyMap()) }
    var verifyingCopies by remember { mutableStateOf(false) }
    var verifyDone by remember { mutableStateOf(0) }
    var verifyTotal by remember { mutableStateOf(0) }
    var verifyJob by remember { mutableStateOf<Job?>(null) }
    val listState = rememberLazyListState()

    suspend fun reload() {
        val (stats, ops) = coroutineScope {
            val statsDeferred = async(Dispatchers.IO) { repo.storageStats() }
            val opsDeferred = async(Dispatchers.IO) { repo.pendingOps() }
            statsDeferred.await() to opsDeferred.await()
        }
        fun recordedSize(entry: CacheEntry): Long? {
            stats.entryFileBytes[entry.localPath]?.let { return it }
            val absolute = File(entry.localPath).absolutePath
            if (absolute == entry.localPath) return null
            return stats.entryFileBytes[absolute]
        }
        fun filePresent(entry: CacheEntry): Boolean {
            val actualBytes = recordedSize(entry) ?: return false
            return entry.size < 0 || actualBytes == entry.size
        }
        val (integrityScan, map) = coroutineScope {
            val integrityDeferred = async(Dispatchers.IO) {
                var presentBytes = 0L
                val actualById = mutableMapOf<String, Long>()
                val byFileId = mutableMapOf<String, OfflineIntegrity>()
                stats.entries.forEach { entry ->
                    val actualBytes = recordedSize(entry)
                    val present = actualBytes != null
                    if (present) presentBytes += actualBytes ?: 0
                    val result = OfflineIntegrity.inspect(
                        filePresent = present,
                        actualBytes = actualBytes ?: 0,
                        recordedBytes = entry.size,
                    )
                    // Most rows are ready. Only exceptions need maps that are
                    // proportional to the library, not to the damage.
                    if (result != OfflineIntegrity.READY) {
                        byFileId[entry.fileId] = result
                        actualById[entry.fileId] = actualBytes ?: 0
                    }
                }
                IntegrityScan(byFileId, presentBytes, actualById)
            }
            val statesDeferred = async(Dispatchers.IO) {
                repo.statesFor(
                    stats.entries.map { it.fileId },
                    localFilePresence = ::filePresent,
                    entryEvidence = stats.entries,
                )
            }
            integrityDeferred.await() to statesDeferred.await()
        }
        entries = stats.entries.sortedWith(
            compareByDescending<CacheEntry> { it.pinned }.thenByDescending { it.lastAccess },
        )
        totalBytes = integrityScan.presentBytes
        pending = ops
        states = map
        // Size evidence is refreshed on every pass. Hash evidence is only
        // produced by the explicit deep check below, and remains meaningful only
        // while the cache row still claims the same verified bytes.
        val entriesById = stats.entries.associateBy { it.fileId }
        deepIntegrity = deepIntegrity.filter { (fileId, damage) ->
            entriesById[fileId]?.localSha256 == damage.localSha256
        }
        val deepResults = deepIntegrity.mapValues { it.value.result }
        integrity = integrityScan.byFileId + deepResults.filterKeys { it !in integrityScan.byFileId }
        integrityBytes = integrityScan.actualBytesByFileId
        loading = false
    }

    var handledSyncAt by remember { mutableStateOf(controller.lastSyncedAt) }
    LaunchedEffect(Unit) { reload() }
    LaunchedEffect(controller.lastSyncedAt) {
        val completedAt = controller.lastSyncedAt
        if (completedAt != null && completedAt != handledSyncAt) {
            handledSyncAt = completedAt
            reload()
        }
    }

    fun setPinned(entry: CacheEntry, pin: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val result = if (pin) {
                // The bytes in this row are already downloaded and verified. Protecting
                // them is a local move into durable offline storage, so it must work even
                // when the PC is unreachable; no second network download is needed.
                withContext(Dispatchers.IO) { repo.pinCached(entry.fileId) }
            } else {
                val removed = withContext(Dispatchers.IO) { repo.unpin(entry.fileId) }
                Repository.PrepareResult(
                    removed,
                    if (removed) null else "Finish or discard the unsent edit before removing protection.",
                    false,
                )
            }
            busy = false
            reload()
            if (result.success) {
                controller.showTransient(if (pin) "Kept offline" else "Protection removed", Tone.SUCCESS)
            } else {
                controller.setNotice(
                    "Could not update",
                    result.message ?: "The offline copy was not changed.",
                    Tone.DANGER,
                )
            }
        }
    }

    fun downloadAgain(entry: CacheEntry) {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.download(
                    fileId = entry.fileId,
                    rootId = entry.rootId,
                    relPath = entry.relPath,
                    name = entry.name,
                    // Zero asks the PC for its current size rather than pinning the damaged row's old size.
                    expectedSize = 0,
                    pin = entry.pinned,
                )
            }
            busy = false
            if (result.success) deepIntegrity = deepIntegrity - entry.fileId
            reload()
            if (result.success) {
                controller.showTransient("Copy downloaded again", Tone.SUCCESS)
            } else {
                controller.setNotice(
                    "Could not download again",
                    result.message ?: "The damaged copy was not replaced. Check the PC connection and try again.",
                    Tone.DANGER,
                )
            }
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

    fun verifyCopies() {
        verifyJob?.let { job ->
            if (job.isActive) {
                job.cancel()
                return
            }
        }
        if (entries.isEmpty() || verifyingCopies) return
        val snapshot = entries
        val startingIntegrity = integrity
        fun copyCount(count: Int): String = if (count == 1) "1 copy" else "${CountFormat.grouped(count.toLong())} copies"
        fun repairCount(count: Int): String = if (count == 1) "1 copy needs repair" else "${CountFormat.grouped(count.toLong())} copies need repair"
        fun repairAdvice(count: Int): String = if (count == 1) "Download it again while your PC is reachable." else "Download them again while your PC is reachable."
        verifyingCopies = true
        verifyDone = 0
        verifyTotal = snapshot.size
        verifyJob = scope.launch {
            try {
                val scan = withContext(Dispatchers.IO) {
                    val damaged = mutableMapOf<String, DeepIntegrity>()
                    var checked = 0
                    var withoutChecksum = 0
                    var alreadyDamaged = 0
                    snapshot.forEachIndexed { index, entry ->
                        ensureActive()
                        val prior = startingIntegrity[entry.fileId] ?: OfflineIntegrity.READY
                        when {
                            prior != OfflineIntegrity.READY -> alreadyDamaged++
                            entry.localSha256.length != 64 -> withoutChecksum++
                            else -> {
                                val file = File(entry.localPath)
                                val actual = try {
                                    file.inputStream().use { input -> CopyIntegrity.hash(input) }
                                } catch (_: Exception) {
                                    null
                                }
                                if (actual == null) {
                                    damaged[entry.fileId] = DeepIntegrity(OfflineIntegrity.MISSING, entry.localSha256)
                                } else {
                                    checked++
                                    if (!actual.equals(entry.localSha256, ignoreCase = true)) {
                                        damaged[entry.fileId] = DeepIntegrity(OfflineIntegrity.HASH_MISMATCH, entry.localSha256)
                                    }
                                }
                            }
                        }
                        val done = index + 1
                        // Thousands of tiny files otherwise produce thousands of
                        // composition writes for one linear progress number.
                        if (done % 25 == 0 || done == snapshot.size) verifyDone = done
                    }
                    CopyVerificationScan(damaged, checked, withoutChecksum, alreadyDamaged)
                }
                if (scan.damaged.isNotEmpty()) {
                    deepIntegrity = deepIntegrity + scan.damaged
                    integrity = integrity + scan.damaged.mapValues { it.value.result }
                    // Damage re-groups the row at the very top. Do not leave the
                    // old scroll position past the one result the person asked for.
                    listState.scrollToItem(0)
                }
                val checked = scan.checked
                val withoutChecksum = scan.withoutChecksum
                val alreadyDamaged = scan.alreadyDamaged
                val damagedCount = scan.damaged.size
                val bodyParts = mutableListOf<String>()
                if (damagedCount > 0) {
                    bodyParts += "${repairCount(damagedCount)}. ${repairAdvice(damagedCount)}"
                } else if (checked > 0) {
                    bodyParts += "No byte damage found in ${copyCount(checked)}."
                } else {
                    bodyParts += "No copies could be byte-checked."
                }
                if (withoutChecksum > 0) {
                    bodyParts += "${copyCount(withoutChecksum)} have no checksum yet, so this check could not prove their bytes."
                }
                if (alreadyDamaged > 0) {
                    bodyParts += "${copyCount(alreadyDamaged)} already had size damage."
                }
                controller.setNotice(
                    if (damagedCount > 0) "Copies need repair" else if (checked > 0) "Copies checked" else "No checksums yet",
                    bodyParts.joinToString(" "),
                    if (damagedCount > 0) Tone.DANGER else if (withoutChecksum > 0 || alreadyDamaged > 0 || checked == 0) Tone.WARNING else Tone.SUCCESS,
                )
            } finally {
                verifyingCopies = false
                verifyDone = 0
                verifyTotal = 0
            }
        }
    }

    fun groupOf(entry: CacheEntry): OfflineGroup = if ((integrity[entry.fileId] ?: OfflineIntegrity.READY) != OfflineIntegrity.READY) {
        OfflineGroup.ATTENTION
    } else when (states[entry.fileId]) {
        DocState.CONFLICT, DocState.ERROR, DocState.UNKNOWN_OUTCOME ->
            OfflineGroup.ATTENTION
        DocState.DELETED -> OfflineGroup.REMOVED
        DocState.SAVED_LOCALLY, DocState.WAITING_TO_SYNC, DocState.SYNCING,
        DocState.HOST_COMMITTED_PENDING_RECONCILE -> OfflineGroup.PENDING
        else -> if (entry.pinned) OfflineGroup.OFFLINE else OfflineGroup.CACHED
    }

    val pinnedCount = entries.count { it.pinned }
    val visibleEntries = remember(entries, query, contentHits) {
        if (query.isBlank()) {
            entries
        } else {
            val contentMatch = contentHits.map { it.fileId }.toSet()
            entries.filter {
                OfflineSearch.matches(it.name, it.relPath, query) || it.fileId in contentMatch
            }
        }
    }
    val hitSnippets = remember(contentHits) { contentHits.associate { it.fileId to it.snippet } }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            eyebrow = "On this phone",
            title = "Offline",
            subtitle = when {
                loading -> "Reading this phone…"
                entries.isEmpty() -> "Verified copies, readable without the network"
                else -> OfflineSummary.subtitle(pinnedCount, entries.size, totalBytes)
            },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    QuietButton(
                        if (verifyingCopies) "Stop" else "Verify",
                        enabled = entries.isNotEmpty(),
                        onClick = { verifyCopies() },
                    )
                    Spacer(Modifier.width(2.dp))
                    IconAction(
                        icon = DocIconKind.Sync,
                        label = "Sync now",
                        enabled = !controller.syncing && controller.host != null,
                        onClick = {
                            controller.syncNow(force = true, manual = true)
                            scope.launch { reload() }
                        },
                    )
                }
            },
        )

        if (loading) {
            SkeletonRows(rows = 3)
            return@Column
        }

        if (entries.isNotEmpty()) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Find offline copies",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }

        if (verifyingCopies) {
            Text(
                "Checking copies · ${CountFormat.grouped(verifyDone.toLong())} of ${CountFormat.grouped(verifyTotal.toLong())}",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Muted,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 3.dp),
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.Top,
        ) {
            if (pending.isNotEmpty()) {
                item(key = "pending-card") {
                    CardSurface(padding = 14) {
                        Column {
                            val summary = OfflineSummary.pendingSummary(
                                pending.map { OfflineSummary.PendingOperation(it.state, it.lastError) },
                            )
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
                                        OfflineSummary.pendingTitle(summary),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = DocColors.Foreground,
                                    )
                                    Text(
                                        if (summary.attention > 0) {
                                            OfflineSummary.pendingAttentionBody(summary)
                                        } else {
                                            "Saved here first. Nothing is lost if the PC stays away."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = DocColors.Muted,
                                    )
                                }
                            }
                            if (summary.decisions > 0 || summary.failures > 0) {
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    if (summary.failures > 0) {
                                        Text(
                                            if (controller.syncing) "Retrying…" else "Retry",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (controller.syncing) DocColors.Faint else DocColors.Accent,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .pressable(
                                                    enabled = !controller.syncing,
                                                    label = "Retry changes that could not be sent",
                                                    onClick = { controller.retrySync() },
                                                )
                                                .padding(horizontal = 9.dp, vertical = 8.dp),
                                        )
                                    }
                                    if (summary.decisions > 0) {
                                        Text(
                                            "Review decisions",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = DocColors.Accent,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .pressable(
                                                    enabled = true,
                                                    label = "Review conflict decisions",
                                                    onClick = { controller.selectTab(Tab.CONFLICTS) },
                                                )
                                                .padding(horizontal = 9.dp, vertical = 8.dp),
                                        )
                                    }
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

            if (visibleEntries.isEmpty()) {
                item(key = "no-search-results") {
                    EmptyState(
                        icon = DocIconKind.Search,
                        title = "No offline copies match",
                        body = if (unindexedCount > 0) {
                            "Search is still reading $unindexedCount copies, so a match inside them cannot show yet."
                        } else {
                            "Try different words. Search covers names, folders and the text inside offline copies."
                        },
                        actionLabel = "Clear search",
                        onAction = { query = "" },
                    )
                }
                return@LazyColumn
            }

            OfflineGroup.values().forEach { group ->
                val rows = visibleEntries.filter { groupOf(it) == group }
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
                                CountFormat.grouped(rows.size.toLong()),
                                style = MaterialTheme.typography.labelSmall,
                                color = DocColors.Faint,
                            )
                        }
                        if (group != OfflineGroup.OFFLINE) {
                            Text(
                                group.hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Faint,
                            )
                        }
                    }
                }
                itemsIndexed(
                    rows,
                    key = { _, entry -> "row-${group.name}-${entry.fileId}" },
                    contentType = { _, _ -> "offline-row" },
                ) { index, entry ->
                    OfflineGroupRow(
                        showDivider = index < rows.lastIndex,
                    ) {
                        OfflineRow(
                            entry = entry,
                            contentSnippet = hitSnippets[entry.fileId],
                            state = states[entry.fileId],
                            integrity = integrity[entry.fileId] ?: OfflineIntegrity.READY,
                            actualBytes = integrityBytes[entry.fileId] ?: 0,
                            busy = busy,
                            onOpen = {
                                val capability = Capabilities.forName(entry.name)
                                // Only editable text belongs in the editor;
                                // everything else opens in the viewer, which
                                // renders what it can and says honestly what
                                // it cannot. The editor would render binary
                                // bytes as document text.
                                if (!Capabilities.isText(capability)) {
                                    controller.openViewer(
                                        ViewerTarget(
                                            fileId = entry.fileId,
                                            name = entry.name,
                                            rootId = entry.rootId,
                                            relPath = entry.relPath,
                                            capability = capability,
                                            mime = "",
                                            size = entry.size,
                                            rev = entry.rev,
                                        ),
                                    )
                                } else {
                                    controller.openEditor(
                                        EditTarget(
                                            fileId = entry.fileId,
                                            name = entry.name,
                                            rootId = entry.rootId,
                                            relPath = entry.relPath,
                                            editable = true,
                                        ),
                                    )
                                }
                            },
                            onTogglePin = { setPinned(entry, !entry.pinned) },
                            onDownloadAgain = { downloadAgain(entry) },
                            onReview = { controller.selectTab(Tab.CONFLICTS) },
                        )
                    }
                }
                item(key = "space-${group.name}") { Spacer(Modifier.height(6.dp)) }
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
private fun OfflineGroupRow(
    showDivider: Boolean,
    content: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxWidth()) {
        Column {
            content()
            if (showDivider) DividerLine(insetStart = 58)
        }
    }
}

@Composable
private fun OfflineRow(
    entry: CacheEntry,
    state: DocState?,
    integrity: OfflineIntegrity,
    actualBytes: Long,
    busy: Boolean,
    contentSnippet: String? = null,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
    onDownloadAgain: () -> Unit,
    onReview: () -> Unit,
) {
    val parent = entry.relPath.substringBeforeLast('/', missingDelimiterValue = "")
    val detail = listOfNotNull(
        StoragePolicy.formatBytes(entry.size),
        parent.ifBlank { null },
    ).joinToString("\u00a0·\u00a0")
    val integrityLabel = when (integrity) {
        OfflineIntegrity.MISSING -> "copy missing · ${StoragePolicy.formatBytes(entry.size)} expected"
        OfflineIntegrity.INCOMPLETE ->
            "copy incomplete · ${StoragePolicy.formatBytes(actualBytes)} of ${StoragePolicy.formatBytes(entry.size)}"
        OfflineIntegrity.SIZE_MISMATCH ->
            "copy size mismatch · ${StoragePolicy.formatBytes(actualBytes)} on phone · ${StoragePolicy.formatBytes(entry.size)} expected"
        OfflineIntegrity.HASH_MISMATCH -> "copy bytes changed · download again"
        OfflineIntegrity.READY -> null
    }
    val shownDetail = if (integrityLabel == null) {
        detail
    } else {
        listOfNotNull(
            integrityLabel,
            parent.ifBlank { null },
        ).joinToString("\u00a0·\u00a0")
    }
    val showState = state != null &&
        state != DocState.CACHED &&
        state != DocState.RECONCILED_WITH_HOST &&
        state != DocState.OFFLINE_PREPARED
    val needsDecision = state == DocState.CONFLICT

    val damaged = integrity != OfflineIntegrity.READY
    val actionText = when {
        needsDecision -> "Review"
        damaged -> "Download again"
        entry.pinned -> "Remove protection"
        else -> "Keep offline"
    }
    val actionDescription = when {
        needsDecision -> "Review the conflict in ${entry.name}"
        damaged -> "Download ${entry.name} again"
        entry.pinned -> "Remove offline protection from ${entry.name}"
        else -> "Keep ${entry.name} offline"
    }
    val actionColor = when {
        needsDecision || damaged -> DocColors.Accent
        entry.pinned -> DocColors.Muted
        else -> DocColors.Accent
    }
    val actionClick = if (needsDecision) onReview else if (damaged) onDownloadAgain else onTogglePin
    val largeText = LocalConfiguration.current.fontScale >= 1.5f
    val quietProtectedRow = entry.pinned && !needsDecision && !damaged

    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .pressable(
                    enabled = integrity == OfflineIntegrity.READY,
                    label = if (needsDecision) "Review the conflict in ${entry.name}" else "Open ${entry.name}",
                    onClick = if (needsDecision) onReview else onOpen,
                )
                .padding(start = 13.dp, end = 5.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (integrity != OfflineIntegrity.READY) {
                // A copy whose integrity needs a decision wears the warning, not
                // its type: the state is the reason the row exists.
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(DocColors.WarningSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    DocIcon(DocIconKind.Alert, DocColors.Warning, size = 16.dp)
                }
            } else {
                // Type identity belongs in the tile; pin state already reads in
                // the row's provenance text, so a green check on every row only
                // erased the type the tile is for.
                FileTypeTile(
                    name = entry.name,
                    capability = Capabilities.forName(entry.name),
                    isDir = false,
                    size = 34.dp,
                )
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    breakingName(entry.name),
                    style = MaterialTheme.typography.titleSmall,
                    color = DocColors.Foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!contentSnippet.isNullOrBlank()) {
                    Spacer(Modifier.height(1.dp))
                    Text(
                        contentSnippet,
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(1.dp))
                Text(
                    shownDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showState) {
                Spacer(Modifier.width(6.dp))
                StatusPill(state!!)
            }
            if (!largeText || quietProtectedRow) {
                Spacer(Modifier.width(4.dp))
                if (quietProtectedRow) {
                    OfflineProtectedRowMenu(
                        entryName = entry.name,
                        enabled = !busy,
                        onRemoveProtection = onTogglePin,
                    )
                } else {
                    OfflineRowAction(
                        text = actionText,
                        color = actionColor,
                        enabled = !busy,
                        description = actionDescription,
                        onClick = actionClick,
                    )
                }
            }
        }
        if (largeText && !quietProtectedRow) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 13.dp, end = 5.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                OfflineRowAction(
                    text = actionText,
                    color = actionColor,
                    enabled = !busy,
                    description = actionDescription,
                    onClick = actionClick,
                )
            }
        }
    }
}

@Composable
private fun OfflineProtectedRowMenu(
    entryName: String,
    enabled: Boolean,
    onRemoveProtection: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(
            icon = DocIconKind.More,
            label = "Actions for $entryName",
            enabled = enabled,
            tint = DocColors.Faint,
            onClick = { open = true },
        )
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier
                .clip(RoundedCornerShape(DocRadii.xl))
                .background(DocColors.Elevated),
        ) {
            DropdownMenuItem(
                text = { Text("Remove protection") },
                enabled = enabled,
                onClick = {
                    open = false
                    onRemoveProtection()
                },
            )
        }
    }
}

@Composable
private fun OfflineRowAction(
    text: String,
    color: androidx.compose.ui.graphics.Color,
    enabled: Boolean,
    description: String,
    onClick: () -> Unit,
) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .pressable(
                enabled = enabled,
                label = description,
                onClick = onClick,
            )
            .padding(horizontal = 9.dp, vertical = 11.dp),
    )
}
