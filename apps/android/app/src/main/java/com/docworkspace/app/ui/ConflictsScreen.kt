package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.ConflictEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class RecoveryItem(
    val rootName: String,
    val canEdit: Boolean,
    val entry: com.docworkspace.app.net.RecoverableDeleteDto,
)

private data class FolderRecoveryItem(
    val rootName: String,
    val canEdit: Boolean,
    val entry: com.docworkspace.app.net.FolderDeletionDto,
)

/**
 * Review is the recovery surface: conflicts that need a choice, and deleted
 * files whose verified PC snapshots can still be put back. Neither list ever
 * discards the other side; restore is a new revision, not a rewind.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConflictsScreen(controller: AppController) {
    val repo = controller.repo
    val scope = rememberCoroutineScope()
    var conflicts by remember { mutableStateOf<List<ConflictEntity>>(emptyList()) }
    var recoveries by remember { mutableStateOf<List<RecoveryItem>>(emptyList()) }
    var folderRecoveries by remember { mutableStateOf<List<FolderRecoveryItem>>(emptyList()) }
    var recoveryError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var recoveryBusyId by remember { mutableStateOf<String?>(null) }
    var recoveryOpIds by remember { mutableStateOf(emptyMap<String, String>()) }
    var recoveryPreviewExpanded by remember { mutableStateOf<String?>(null) }
    var recoveryPreviews by remember { mutableStateOf(emptyMap<String, com.docworkspace.app.net.VersionContentDto>()) }
    var recoveryPreviewErrors by remember { mutableStateOf(emptyMap<String, String>()) }
    var recoveryPreviewLoading by remember { mutableStateOf(emptySet<String>()) }
    var phoneExpanded by remember { mutableStateOf<String?>(null) }
    var hostExpanded by remember { mutableStateOf<String?>(null) }
    var hostPreviews by remember { mutableStateOf(emptyMap<String, String>()) }
    var hostPreviewErrors by remember { mutableStateOf(emptyMap<String, String>()) }
    var hostPreviewLoading by remember { mutableStateOf(emptySet<String>()) }
    var confirmAction by remember { mutableStateOf<Pair<ConflictEntity, String>?>(null) }
    var confirmRecovery by remember { mutableStateOf<RecoveryItem?>(null) }
    var confirmPurge by remember { mutableStateOf<RecoveryItem?>(null) }
    var confirmFolderRecovery by remember { mutableStateOf<FolderRecoveryItem?>(null) }
    var confirmFolderPurge by remember { mutableStateOf<FolderRecoveryItem?>(null) }
    var purgeBusyIds by remember { mutableStateOf(emptySet<String>()) }
    var folderPurgeBusyIds by remember { mutableStateOf(emptySet<String>()) }
    var reviewFilter by remember { mutableStateOf("all") }

    suspend fun reload() {
        conflicts = withContext(Dispatchers.IO) { repo.conflicts() }
        val items = mutableListOf<RecoveryItem>()
        val folderItems = mutableListOf<FolderRecoveryItem>()
        val failedRoots = mutableListOf<String>()
        val rootsResult = withContext(Dispatchers.IO) { repo.roots() }
        rootsResult.onSuccess { roots ->
            roots.filter { !it.paused && !it.missing }.forEach { root ->
                val result = withContext(Dispatchers.IO) { repo.recoverableDeleted(root.rootId) }
                val folderResult = withContext(Dispatchers.IO) { repo.recoverableFolders(root.rootId) }
                result.onSuccess { deleted ->
                    deleted.forEach { entry ->
                        items += RecoveryItem(
                            rootName = root.name,
                            canEdit = root.canEdit,
                            entry = entry,
                        )
                    }
                }.onFailure {
                    failedRoots += root.name
                }
                folderResult.onSuccess { folders ->
                    folders.forEach { entry ->
                        folderItems += FolderRecoveryItem(
                            rootName = root.name,
                            canEdit = root.canEdit,
                            entry = entry,
                        )
                    }
                }.onFailure {
                    if (!failedRoots.contains(root.name)) failedRoots += root.name
                }
            }
            recoveries = items.sortedByDescending { it.entry.deletedAt }
            folderRecoveries = folderItems.sortedByDescending { it.entry.deletedAt }
            recoveryError = if (failedRoots.isEmpty()) {
                null
            } else {
                "Could not check recovery copies in ${failedRoots.joinToString(", ")}. The PC may still be starting; refresh before relying on this list."
            }
        }.onFailure {
            recoveries = emptyList()
            folderRecoveries = emptyList()
            recoveryError = com.docworkspace.app.net.HostFailure.from(it).detail
        }
        loading = false
    }

    LaunchedEffect(Unit) { reload() }

    fun loadHostPreview(conflict: ConflictEntity) {
        if (conflict.id in hostPreviewLoading) return
        hostPreviewErrors = hostPreviewErrors - conflict.id
        hostPreviewLoading = hostPreviewLoading + conflict.id
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.hostTextPreview(conflict.fileId) }
            hostPreviewLoading = hostPreviewLoading - conflict.id
            result.onSuccess {
                hostPreviews = hostPreviews + (conflict.id to it)
            }.onFailure { error ->
                val readable = (error as? com.docworkspace.app.net.HostFailure)?.detail
                    ?: error.message
                    ?: "The PC copy could not be read."
                hostPreviewErrors = hostPreviewErrors + (conflict.id to readable)
            }
        }
    }

    fun toggleHostPreview(conflict: ConflictEntity) {
        if (hostExpanded == conflict.id) {
            hostExpanded = null
            return
        }
        hostExpanded = conflict.id
        if (!hostPreviews.containsKey(conflict.id)) loadHostPreview(conflict)
    }

    fun resolve(conflict: ConflictEntity, action: String) {
        if (busyId != null) return
        busyId = conflict.id
        scope.launch {
            val result: Result<String> = withContext(Dispatchers.IO) {
                runCatching {
                    when (action) {
                        "mine" -> {
                            val report = repo.keepMine(conflict)
                            if (report.applied > 0) "Your version replaced the copy on the PC."
                            else report.message ?: "The PC did not accept the change, so nothing was replaced."
                        }

                        "host" -> if (repo.keepHost(conflict)) {
                            "The PC version is now on this phone. Your edit remains as a separate conflict file on the PC."
                        } else {
                            error("Could not download the PC version. Stay connected to your PC and try again.")
                        }

                        else -> if (repo.keepBoth(conflict)) {
                            "The PC version is now the document. Your edit is also kept in a private copy on this phone."
                        } else {
                            error("Could not keep both versions. Stay connected to your PC and try again.")
                        }
                    }
                }
            }
            busyId = null
            reload()
            controller.afterConflictChange()
            result.onSuccess {
                // The person already confirmed the consequential choice and can
                // see the row leave Review. Do not make them dismiss a second
                // success dialog before they can resolve the next conflict.
                controller.showTransient(it, Tone.SUCCESS)
            }.onFailure {
                controller.setNotice("Still unresolved", it.message ?: "Try again", Tone.DANGER)
            }
        }
    }

    fun loadRecoveryPreview(item: RecoveryItem) {
        val versionId = item.entry.versionId
        if (versionId in recoveryPreviewLoading) return
        recoveryPreviewErrors = recoveryPreviewErrors - versionId
        recoveryPreviewLoading = recoveryPreviewLoading + versionId
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.versionContent(versionId) }
            recoveryPreviewLoading = recoveryPreviewLoading - versionId
            result.onSuccess {
                recoveryPreviews = recoveryPreviews + (versionId to it)
            }.onFailure { error ->
                recoveryPreviewErrors = recoveryPreviewErrors + (versionId to com.docworkspace.app.net.HostFailure.from(error).detail)
            }
        }
    }

    fun toggleRecoveryPreview(item: RecoveryItem) {
        val versionId = item.entry.versionId
        if (recoveryPreviewExpanded == versionId) {
            recoveryPreviewExpanded = null
            return
        }
        recoveryPreviewExpanded = versionId
        if (!recoveryPreviews.containsKey(versionId)) loadRecoveryPreview(item)
    }

    fun restoreRecovery(item: RecoveryItem) {
        val entry = item.entry
        if (recoveryBusyId != null || !entry.backupAvailable) return
        if (!item.canEdit) {
            controller.setNotice(
                "This share is view only",
                "${entry.name} cannot be restored from this phone because the PC does not allow changes here.",
                Tone.WARNING,
            )
            return
        }
        val opId = recoveryOpIds[entry.versionId] ?: java.util.UUID.randomUUID().toString().also {
            recoveryOpIds = recoveryOpIds + (entry.versionId to it)
        }
        recoveryBusyId = entry.fileId
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.restoreVersion(entry.fileId, entry.versionId, opId)
            }
            recoveryBusyId = null
            result.onSuccess { outcome ->
                when (outcome.status) {
                    "APPLIED" -> {
                        recoveryOpIds = recoveryOpIds - entry.versionId
                        controller.setNotice(
                            "File recovered",
                            "${entry.name} was restored to ${entry.relPath} as revision ${outcome.newRev} on the PC.",
                            Tone.SUCCESS,
                        )
                    }
                    "UNKNOWN" -> controller.setNotice(
                        "Recovery needs checking",
                        outcome.detail ?: "The PC cannot prove whether the restore finished. Check the file before trying again.",
                        Tone.WARNING,
                    )
                    else -> controller.setNotice(
                        "Not restored",
                        outcome.detail ?: outcome.error ?: "The PC refused the restore. Nothing was overwritten.",
                        Tone.WARNING,
                    )
                }
            }.onFailure {
                controller.setNotice(
                    "Not restored",
                    com.docworkspace.app.net.HostFailure.from(it).detail,
                    Tone.DANGER,
                )
            }
            reload()
        }
    }

    fun purgeRecovery(item: RecoveryItem) {
        val entry = item.entry
        if (entry.fileId in purgeBusyIds || !item.canEdit) return
        purgeBusyIds = purgeBusyIds + entry.fileId
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.purgeDeletedRecovery(entry.fileId) }
            purgeBusyIds = purgeBusyIds - entry.fileId
            result.onSuccess { response ->
                controller.setNotice(
                    "Recovery copy removed",
                    "${entry.name} is no longer recoverable. " +
                        "${com.docworkspace.app.core.StoragePolicy.formatBytes(response.freedBytes)} of backup storage was released.",
                    Tone.SUCCESS,
                )
            }.onFailure {
                controller.setNotice(
                    "Recovery copy was not removed",
                    com.docworkspace.app.net.HostFailure.from(it).detail,
                    Tone.DANGER,
                )
            }
            reload()
        }
    }

    fun restoreFolder(item: FolderRecoveryItem) {
        val entry = item.entry
        if (recoveryBusyId != null || !entry.backupAvailable) return
        if (!item.canEdit) {
            controller.setNotice(
                "This share is view only",
                "${entry.name} cannot be restored from this phone because the PC does not allow changes here.",
                Tone.WARNING,
            )
            return
        }
        val opId = recoveryOpIds[entry.deletionId] ?: java.util.UUID.randomUUID().toString().also {
            recoveryOpIds = recoveryOpIds + (entry.deletionId to it)
        }
        recoveryBusyId = entry.deletionId
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.restoreFolderRecovery(entry.deletionId, opId)
            }
            recoveryBusyId = null
            result.onSuccess { outcome ->
                when (outcome.status) {
                    "APPLIED" -> {
                        recoveryOpIds = recoveryOpIds - entry.deletionId
                        // Restored descendants may previously have been marked
                        // host-deleted in the offline cache. Reconcile now so
                        // opening one does not depend on a later background sync.
                        controller.syncNow(announce = false)
                        controller.setNotice(
                            "Folder recovered",
                            "${entry.name} was restored to ${entry.relPath} on the PC.",
                            Tone.SUCCESS,
                        )
                    }
                    else -> controller.setNotice(
                        "Not restored",
                        outcome.detail ?: outcome.error ?: "The PC refused the restore. Nothing was overwritten.",
                        Tone.WARNING,
                    )
                }
            }.onFailure {
                controller.setNotice(
                    "Not restored",
                    com.docworkspace.app.net.HostFailure.from(it).detail,
                    Tone.DANGER,
                )
            }
            reload()
        }
    }

    fun purgeFolder(item: FolderRecoveryItem) {
        val entry = item.entry
        if (entry.deletionId in folderPurgeBusyIds || !item.canEdit) return
        folderPurgeBusyIds = folderPurgeBusyIds + entry.deletionId
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.purgeFolderRecovery(entry.deletionId) }
            folderPurgeBusyIds = folderPurgeBusyIds - entry.deletionId
            result.onSuccess { response ->
                controller.setNotice(
                    "Folder recovery removed",
                    if (response.freedBytes >= 0) {
                        "${entry.name} is no longer recoverable. " +
                            "${com.docworkspace.app.core.StoragePolicy.formatBytes(response.freedBytes)} of recovery storage was released."
                    } else {
                        "${entry.name} is no longer recoverable. Its recovery storage was released."
                    },
                    Tone.SUCCESS,
                )
            }.onFailure {
                controller.setNotice(
                    "Folder recovery was not removed",
                    com.docworkspace.app.net.HostFailure.from(it).detail,
                    Tone.DANGER,
                )
            }
            reload()
        }
    }

    val effectiveFilter = when {
        reviewFilter == "conflicts" && conflicts.isEmpty() -> "all"
        reviewFilter == "recovery" && recoveries.isEmpty() && folderRecoveries.isEmpty() -> "all"
        else -> reviewFilter
    }
    val visibleConflicts = if (effectiveFilter == "recovery") emptyList() else conflicts
    val visibleRecoveries = if (effectiveFilter == "conflicts") emptyList() else recoveries
    val visibleFolderRecoveries = if (effectiveFilter == "conflicts") emptyList() else folderRecoveries
    val workCount = conflicts.size + recoveries.size + folderRecoveries.size
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            eyebrow = if (workCount == 0 && !loading) "Nothing waiting" else "Needs you",
            title = "Review",
            subtitle = when {
                loading -> "Checking this phone and your PC…"
                workCount == 0 -> null
                else -> listOfNotNull(
                    if (conflicts.isNotEmpty()) {
                        "${conflicts.size} conflict${if (conflicts.size == 1) "" else "s"}"
                    } else null,
                    if (recoveries.isNotEmpty()) {
                        "${recoveries.size} recoverable file${if (recoveries.size == 1) "" else "s"}"
                    } else null,
                    if (folderRecoveries.isNotEmpty()) {
                        "${folderRecoveries.size} recoverable folder${if (folderRecoveries.size == 1) "" else "s"}"
                    } else null,
                ).joinToString(" · ")
            },
            trailing = { QuietButton("Refresh") { scope.launch { loading = true; reload() } } },
        )

        if (loading) {
            SkeletonRows(rows = 3)
            return@Column
        }

        if (workCount == 0 && recoveryError == null) {
            EmptyState(
                icon = DocIconKind.Check,
                title = "Nothing to review",
                body = "If the same document changes in two places, both versions are kept here. Deleted files and folders with verified recovery copies can be put back here.",
                actionLabel = "Back to browsing",
                onAction = { controller.selectTab(Tab.BROWSE) },
            )
            return@Column
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (conflicts.isNotEmpty() && (recoveries.isNotEmpty() || folderRecoveries.isNotEmpty())) {
                item(key = "review-filter") {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Chip(text = "All", active = effectiveFilter == "all", onClick = { reviewFilter = "all" })
                        Chip(text = "Conflicts", active = effectiveFilter == "conflicts", onClick = { reviewFilter = "conflicts" })
                        Chip(text = "Deleted items", active = effectiveFilter == "recovery", onClick = { reviewFilter = "recovery" })
                    }
                }
            }

            if (recoveryError != null) {
                item(key = "recovery-error") {
                    Banner(
                        title = "Recovery copies are not fully checked",
                        body = recoveryError ?: "The PC did not answer.",
                        tone = Tone.WARNING,
                        actionLabel = "Try again",
                        onAction = { scope.launch { loading = true; reload() } },
                    )
                }
            }

            if (visibleConflicts.isNotEmpty()) {
                item(key = "conflict-label") { SectionLabel("Conflicts", modifier = Modifier.padding(start = 8.dp)) }
                items(visibleConflicts, key = { it.id }) { conflict ->
                    ConflictCard(
                        conflict = conflict,
                        busy = busyId == conflict.id,
                        phoneExpanded = phoneExpanded == conflict.id,
                        hostExpanded = hostExpanded == conflict.id,
                        hostPreview = hostPreviews[conflict.id],
                        hostPreviewError = hostPreviewErrors[conflict.id],
                        hostPreviewLoading = conflict.id in hostPreviewLoading,
                        onTogglePhonePreview = {
                            phoneExpanded = if (phoneExpanded == conflict.id) null else conflict.id
                            // The phone window centres on the difference from the PC
                            // copy; without that copy it can only parrot the shared
                            // head. Fetch it the moment either preview opens.
                            if (phoneExpanded != null && !hostPreviews.containsKey(conflict.id)) {
                                loadHostPreview(conflict)
                            }
                        },
                        onToggleHostPreview = { toggleHostPreview(conflict) },
                        onRetryHostPreview = { loadHostPreview(conflict) },
                        onResolve = { action ->
                            if (action == "both") {
                                resolve(conflict, action)
                            } else {
                                confirmAction = conflict to action
                            }
                        },
                    )
                }
            }

            if (visibleRecoveries.isNotEmpty()) {
                item(key = "recovery-label") {
                    SectionLabel("Recover deleted files", modifier = Modifier.padding(start = 8.dp))
                }
                visibleRecoveries.forEachIndexed { index, recovery ->
                    item(key = recovery.entry.fileId + recovery.entry.versionId) {
                        RecoveryCard(
                            item = recovery,
                            busy = recoveryBusyId == recovery.entry.fileId,
                            previewExpanded = recoveryPreviewExpanded == recovery.entry.versionId,
                            preview = recoveryPreviews[recovery.entry.versionId],
                            previewError = recoveryPreviewErrors[recovery.entry.versionId],
                            previewLoading = recovery.entry.versionId in recoveryPreviewLoading,
                            onTogglePreview = { toggleRecoveryPreview(recovery) },
                            onRetryPreview = { loadRecoveryPreview(recovery) },
                            onRestore = { confirmRecovery = recovery },
                            purgeBusy = recovery.entry.fileId in purgeBusyIds,
                            onPurge = { confirmPurge = recovery },
                        )
                    }
                    if (index != visibleRecoveries.lastIndex) {
                        item(key = "recovery-divider-${recovery.entry.fileId}") { DividerLine() }
                    }
                }
            }

            if (visibleFolderRecoveries.isNotEmpty()) {
                item(key = "folder-recovery-label") {
                    SectionLabel("Recover deleted folders", modifier = Modifier.padding(start = 8.dp))
                }
                visibleFolderRecoveries.forEachIndexed { index, folderRecovery ->
                    item(key = folderRecovery.entry.deletionId) {
                        FolderRecoveryCard(
                            item = folderRecovery,
                            busy = recoveryBusyId == folderRecovery.entry.deletionId,
                            purgeBusy = folderRecovery.entry.deletionId in folderPurgeBusyIds,
                            onRestore = { confirmFolderRecovery = folderRecovery },
                            onPurge = { confirmFolderPurge = folderRecovery },
                        )
                    }
                    if (index != visibleFolderRecoveries.lastIndex) {
                        item(key = "folder-recovery-divider-${folderRecovery.entry.deletionId}") { DividerLine() }
                    }
                }
            }

            item(key = "footer") {
                val footerText = when (effectiveFilter) {
                    "conflicts" ->
                        "DocWorkspace never merges documents for you. Both versions are kept, and PC history retains earlier revisions."
                    "recovery" ->
                        "Restoring a deleted file creates a new PC revision. Restoring a folder brings back the whole tree that was moved into recovery."
                    else ->
                        "DocWorkspace never merges documents for you. Deleted files and folders keep separate recovery copies until you restore or permanently remove them."
                }
                Text(
                    footerText,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            }
        }
    }

    val choosing = confirmAction
    if (choosing != null) {
        val conflict = choosing.first
        val useMine = choosing.second == "mine"
        ConfirmDialog(
            title = if (useMine) "Use this phone's version?" else "Use the PC version?",
            body = if (useMine) {
                "Your version becomes the document on the PC, replacing its current copy. " +
                    "The older PC revision remains in the PC's version history."
            } else {
                "The PC version becomes the document on this phone. Your edit is not merged into it, but remains as a separate conflict file on the PC."
            },
            confirmLabel = if (useMine) "Use my version" else "Use the PC version",
            destructive = true,
            onConfirm = { resolve(conflict, choosing.second) },
            onDismiss = { confirmAction = null },
        )
    }

    val recovering = confirmRecovery
    if (recovering != null) {
        val entry = recovering.entry
        ConfirmDialog(
            title = "Restore ${entry.name}?",
            body = "The verified copy kept as revision ${entry.versionRev} returns to ${entry.relPath}. The restore is written as a new revision on the PC rather than rewinding history.",
            confirmLabel = "Restore",
            onConfirm = {
                confirmRecovery = null
                restoreRecovery(recovering)
            },
            onDismiss = { confirmRecovery = null },
        )
    }

    val purging = confirmPurge
    if (purging != null) {
        val entry = purging.entry
        ConfirmDialog(
            title = "Delete this copy forever?",
            body = "Every preserved copy of ${entry.name} is removed from version history. The file is already gone from its Windows folder. This cannot be undone.",
            confirmLabel = "Delete forever",
            destructive = true,
            onConfirm = {
                confirmPurge = null
                purgeRecovery(purging)
            },
            onDismiss = { confirmPurge = null },
        )
    }

    val recoveringFolder = confirmFolderRecovery
    if (recoveringFolder != null) {
        val entry = recoveringFolder.entry
        ConfirmDialog(
            title = "Restore ${entry.name}?",
            body = "The whole folder returns to ${entry.relPath}. ${folderRecoverySentence(entry)} If something new already uses that place, the PC refuses rather than replacing it.",
            confirmLabel = "Restore folder",
            onConfirm = {
                confirmFolderRecovery = null
                restoreFolder(recoveringFolder)
            },
            onDismiss = { confirmFolderRecovery = null },
        )
    }

    val purgingFolder = confirmFolderPurge
    if (purgingFolder != null) {
        val entry = purgingFolder.entry
        ConfirmDialog(
            title = "Delete this folder copy forever?",
            body = "The recovery copy of ${entry.name} is removed permanently. The folder is already gone from its Windows folder. This cannot be undone.",
            confirmLabel = "Delete forever",
            destructive = true,
            onConfirm = {
                confirmFolderPurge = null
                purgeFolder(purgingFolder)
            },
            onDismiss = { confirmFolderPurge = null },
        )
    }
}

private fun recoveryTime(at: Long): String =
    if (at <= 0L) {
        "unknown time"
    } else {
        SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(at))
    }

private fun folderRecoveryContents(entry: com.docworkspace.app.net.FolderDeletionDto): String =
    if (entry.fileCount < 0 || entry.folderCount < 0 || entry.totalBytes < 0 || entry.linkCount < 0) {
        "contents not counted"
    } else if (entry.fileCount == 0L && entry.folderCount == 0L && entry.linkCount == 0L) {
        "empty"
    } else {
        listOfNotNull(
            "${entry.fileCount} file${if (entry.fileCount == 1L) "" else "s"}",
            "${entry.folderCount} folder${if (entry.folderCount == 1L) "" else "s"}",
            if (entry.linkCount > 0) "${entry.linkCount} link${if (entry.linkCount == 1L) "" else "s"}" else null,
            com.docworkspace.app.core.StoragePolicy.formatBytes(entry.totalBytes),
        ).joinToString(" · ")
    }

private fun folderRecoverySentence(entry: com.docworkspace.app.net.FolderDeletionDto): String =
    if (entry.fileCount < 0 || entry.folderCount < 0 || entry.linkCount < 0) {
        "Its exact contents were not counted, but the whole recovery tree returns."
    } else if (entry.fileCount == 0L && entry.folderCount == 0L && entry.linkCount == 0L) {
        "It was empty when deleted."
    } else {
        "It contains " + listOfNotNull(
            "${entry.fileCount} file${if (entry.fileCount == 1L) "" else "s"}",
            "${entry.folderCount} folder${if (entry.folderCount == 1L) "" else "s"}",
            if (entry.linkCount > 0) "${entry.linkCount} link${if (entry.linkCount == 1L) "" else "s"}" else null,
        ).joinToString(", ") + "."
    }

@Composable
private fun FolderRecoveryCard(
    item: FolderRecoveryItem,
    busy: Boolean,
    purgeBusy: Boolean,
    onRestore: () -> Unit,
    onPurge: () -> Unit,
) {
    val entry = item.entry
    CardSurface(padding = 0, flat = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (entry.backupAvailable) DocColors.AccentSoft else DocColors.Subtle),
                contentAlignment = Alignment.Center,
            ) {
                DocIcon(
                    if (entry.backupAvailable) DocIconKind.Folder else DocIconKind.Alert,
                    if (entry.backupAvailable) DocColors.Accent else DocColors.Warning,
                    size = 16.dp,
                )
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    breakingName(entry.name),
                    style = MaterialTheme.typography.titleMedium,
                    color = DocColors.Foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOf(
                        folderRecoveryContents(entry),
                        recoveryTime(entry.deletedAt),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${item.rootName} · ${entry.relPath}",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!entry.backupAvailable) {
                    Text(
                        "The recovery folder is missing or incomplete on the PC.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Warning,
                    )
                } else if (!item.canEdit) {
                    Text(
                        "View only share",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            if (busy) {
                Text(
                    "Restoring…",
                    style = MaterialTheme.typography.labelMedium,
                    color = DocColors.Muted,
                )
            } else {
                Text(
                    "Restore",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (entry.backupAvailable && item.canEdit && !purgeBusy) DocColors.Accent else DocColors.Faint,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .pressable(
                            enabled = entry.backupAvailable && item.canEdit && !purgeBusy,
                            label = "Restore folder ${entry.name}",
                            onClick = onRestore,
                        )
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                )
            }
            RecoveryDangerMenu(
                itemName = entry.name,
                enabled = item.canEdit && !busy && !purgeBusy,
                busy = purgeBusy,
                onDeleteForever = onPurge,
            )
        }
    }
}

@Composable
private fun RecoveryDangerMenu(
    itemName: String,
    enabled: Boolean,
    busy: Boolean,
    onDeleteForever: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(
            icon = DocIconKind.More,
            label = "More recovery actions for $itemName",
            enabled = enabled || busy,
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
                text = {
                    Text(
                        if (busy) "Removing…" else "Delete forever",
                        color = if (enabled) DocColors.Danger else DocColors.Faint,
                    )
                },
                enabled = enabled,
                onClick = {
                    open = false
                    onDeleteForever()
                },
            )
        }
    }
}

@Composable
private fun RecoveryCard(
    item: RecoveryItem,
    busy: Boolean,
    previewExpanded: Boolean,
    preview: com.docworkspace.app.net.VersionContentDto?,
    previewError: String?,
    previewLoading: Boolean,
    onTogglePreview: () -> Unit,
    onRetryPreview: () -> Unit,
    onRestore: () -> Unit,
    purgeBusy: Boolean,
    onPurge: () -> Unit,
) {
    val entry = item.entry
    CardSurface(padding = 0, flat = true) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (entry.backupAvailable) DocColors.AccentSoft else DocColors.Subtle),
                contentAlignment = Alignment.Center,
            ) {
                DocIcon(
                    if (entry.backupAvailable) DocIconKind.Undo else DocIconKind.Alert,
                    if (entry.backupAvailable) DocColors.Accent else DocColors.Warning,
                    size = 16.dp,
                )
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    breakingName(entry.name),
                    style = MaterialTheme.typography.titleMedium,
                    color = DocColors.Foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOf(
                        "revision ${entry.versionRev}",
                        recoveryTime(entry.deletedAt),
                        com.docworkspace.app.core.StoragePolicy.formatBytes(entry.versionSize),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${item.rootName} · ${entry.relPath}",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!entry.backupAvailable) {
                    Text(
                        "The backup file is missing on the PC, so this row cannot be restored.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Warning,
                    )
                } else if (!item.canEdit) {
                    Text(
                        "View only share",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            if (busy) {
                Text(
                    "Restoring…",
                    style = MaterialTheme.typography.labelMedium,
                    color = DocColors.Muted,
                )
            } else {
                Text(
                    "Restore",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (entry.backupAvailable && item.canEdit && !purgeBusy) DocColors.Accent else DocColors.Faint,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .pressable(
                            enabled = entry.backupAvailable && item.canEdit && !purgeBusy,
                            label = "Restore ${entry.name}",
                            onClick = onRestore,
                        )
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                )
            }
            RecoveryDangerMenu(
                itemName = entry.name,
                enabled = item.canEdit && !purgeBusy && !busy,
                busy = purgeBusy,
                onDeleteForever = onPurge,
            )
        }

        val canPreview = com.docworkspace.app.core.Capabilities.isText(
            com.docworkspace.app.core.Capabilities.resolve("", entry.name),
        )
        if (canPreview) {
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().padding(start = 45.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (previewExpanded) "Hide preview" else "Preview copy",
                    style = MaterialTheme.typography.labelMedium,
                    color = DocColors.Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .pressable(label = "Preview ${entry.name}", onClick = onTogglePreview)
                        .padding(horizontal = 2.dp, vertical = 8.dp),
                )
                if (previewLoading) {
                    Text(
                        "Reading the PC copy…",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Faint,
                    )
                }
            }
            if (previewExpanded) {
                when {
                    preview != null -> {
                        if (!preview.matchesRecorded) {
                            Text(
                                "This copy does not match the PC's recorded checksum. Restore is blocked until the backup is repaired.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Warning,
                            )
                            Spacer(Modifier.height(5.dp))
                        }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(DocColors.Inset)
                                .verticalScroll(rememberScrollState())
                                .padding(11.dp),
                        ) {
                            Text(
                                preview.text,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = DocColors.Foreground,
                            )
                        }
                    }
                    previewError != null -> {
                        Text(
                            previewError,
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Warning,
                        )
                        Text(
                            "Try again",
                            style = MaterialTheme.typography.labelMedium,
                            color = DocColors.Accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .pressable(label = "Retry preview", onClick = onRetryPreview)
                                .padding(vertical = 7.dp),
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun ConflictCard(
    conflict: ConflictEntity,
    busy: Boolean,
    phoneExpanded: Boolean,
    hostExpanded: Boolean,
    hostPreview: String?,
    hostPreviewError: String?,
    hostPreviewLoading: Boolean,
    onTogglePhonePreview: () -> Unit,
    onToggleHostPreview: () -> Unit,
    onRetryHostPreview: () -> Unit,
    onResolve: (String) -> Unit,
) {
    CardSurface(padding = 16) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(DocColors.WarningSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    DocIcon(DocIconKind.Alert, DocColors.Warning, size = 17.dp)
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        breakingName(conflict.name),
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "Changed on your phone and on your PC",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Text(
                "Your edit was based on revision ${conflict.localBaseRev}. The PC is at revision ${conflict.hostRev}, " +
                    "so its copy changed after you started. Both versions were kept.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
            )

            val binaryLocal = conflict.localPayloadPath.isNotBlank()
            Spacer(Modifier.height(12.dp))
            VersionPanel(
                label = "On this phone",
                detail = if (binaryLocal) {
                    "Your edited document · ${com.docworkspace.app.core.StoragePolicy.formatBytes(conflict.localPayloadBytes)} · revision ${conflict.localBaseRev}"
                } else {
                    "Your edit · revision ${conflict.localBaseRev}"
                },
                tone = DocColors.AccentSoft,
                dot = DocColors.Accent,
                preview = if (!binaryLocal && phoneExpanded) com.docworkspace.app.core.ConflictPreview.aroundFirstDifference(conflict.localContent, hostPreview ?: "") else null,
                onToggle = if (binaryLocal) null else onTogglePhonePreview,
                expanded = phoneExpanded && !binaryLocal,
                toggleLabel = "Preview your version",
            )
            Spacer(Modifier.height(8.dp))
            VersionPanel(
                label = "On the PC",
                detail = "Newer copy · revision ${conflict.hostRev}",
                tone = DocColors.Subtle,
                dot = DocColors.Muted,
                preview = when {
                    binaryLocal || !hostExpanded -> null
                    hostPreview != null -> com.docworkspace.app.core.ConflictPreview.aroundFirstDifference(hostPreview, conflict.localContent)
                    hostPreviewError != null -> hostPreviewError
                    else -> null
                },
                previewIsError = !binaryLocal && hostExpanded && hostPreviewError != null,
                previewLoading = !binaryLocal && hostExpanded && hostPreviewLoading,
                onToggle = if (binaryLocal) null else onToggleHostPreview,
                onRetryPreview = onRetryHostPreview,
                expanded = hostExpanded && !binaryLocal,
                toggleLabel = "Preview the PC version",
            )

            Spacer(Modifier.height(14.dp))
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        color = DocColors.Muted,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(9.dp))
                    Text("Applying your choice…", style = MaterialTheme.typography.bodySmall, color = DocColors.Muted)
                }
            } else {
                ChoiceRow(
                    title = "Use my version",
                    detail = "Replaces the PC copy with what you wrote here.",
                    primary = true,
                    onClick = { onResolve("mine") },
                )
                Spacer(Modifier.height(7.dp))
                ChoiceRow(
                    title = "Use the PC version",
                    detail = "The PC copy comes to this phone. Your edit remains as a separate conflict file on the PC.",
                    primary = false,
                    onClick = { onResolve("host") },
                )
                Spacer(Modifier.height(7.dp))
                ChoiceRow(
                    title = "Keep a phone copy too",
                    detail = "The PC copy becomes the document. Your edit also stays in a private copy on this phone.",
                    primary = false,
                    onClick = { onResolve("both") },
                )
            }
        }
    }
}

@Composable
private fun VersionPanel(
    label: String,
    detail: String,
    tone: androidx.compose.ui.graphics.Color,
    dot: androidx.compose.ui.graphics.Color,
    preview: String?,
    onToggle: (() -> Unit)?,
    expanded: Boolean,
    toggleLabel: String,
    onRetryPreview: (() -> Unit)? = null,
    previewLoading: Boolean = false,
    previewIsError: Boolean = false,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(tone)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(dot)
            Spacer(Modifier.width(7.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = DocColors.Foreground)
            Spacer(Modifier.weight(1f))
            if (onToggle != null) {
                Text(
                    if (expanded) "Hide" else "Preview",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .pressable(label = if (expanded) "Hide preview" else toggleLabel, onClick = onToggle)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(detail, style = MaterialTheme.typography.bodySmall, color = DocColors.Muted)
        if (previewLoading) {
            Spacer(Modifier.height(9.dp))
            Text(
                "Reading the PC copy…",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
            )
        }
        if (preview != null) {
            Spacer(Modifier.height(9.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(DocColors.Elevated)
                    .padding(10.dp),
            ) {
                Text(
                    if (preview.isBlank()) "(empty)" else preview,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (previewIsError) DocColors.Danger else DocColors.Foreground,
                )
                if (previewIsError && onRetryPreview != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Try again",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .pressable(label = "Try reading the PC copy again", onClick = onRetryPreview)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(
    title: String,
    detail: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (primary) DocColors.Ink else DocColors.Subtle)
            .pressable(label = title, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = if (primary) DocColors.OnInk else DocColors.Foreground,
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = if (primary) DocColors.OnInk.copy(alpha = 0.75f) else DocColors.Muted,
            )
        }
    }
}
