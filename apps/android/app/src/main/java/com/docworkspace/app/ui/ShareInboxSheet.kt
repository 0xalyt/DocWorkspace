package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.net.RootDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class ShareDestination(
    val key: String,
    val rootId: String,
    val dirPath: String,
    val title: String,
    val subtitle: String,
)

/**
 * Android's share sheet hands DocWorkspace temporary permission, not a durable
 * file. By the time this chooser appears the bytes are already copied privately
 * on the phone; the only decision left is where on the PC they should be created.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareInboxSheet(controller: AppController) {
    val rows = controller.incomingShares
    val hidden = controller.hiddenIncomingShareBatches()
    val batchRows = rows
        .groupBy { it.batchId }
        .entries
        .firstOrNull { it.key !in hidden }
        ?.toPair()
    if (batchRows == null && !controller.incomingSharePreparing) return

    ModalBottomSheet(
        onDismissRequest = {
            batchRows?.first?.let(controller::hideIncomingShareBatch)
        },
        containerColor = DocColors.Elevated,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        if (batchRows == null) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 30.dp),
            ) {
                Text(
                    "Receiving shared files",
                    style = MaterialTheme.typography.headlineSmall,
                    color = DocColors.Foreground,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Copying them safely on this phone before any destination is chosen. Do not close DocWorkspace while this finishes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
            }
            return@ModalBottomSheet
        }

        val (batchId, batch) = batchRows
        var shares by remember(batchId) { mutableStateOf<List<RootDto>?>(null) }
        var selectedKey by remember(batchId) { mutableStateOf<String?>(null) }
        var confirmDiscard by remember(batchId) { mutableStateOf(false) }

        LaunchedEffect(batchId) {
            val cached = withContext(Dispatchers.IO) { controller.repo.cachedShares() }
            shares = cached
            val live = withContext(Dispatchers.IO) { controller.repo.roots() }
            live.onSuccess { shares = it }
        }

        val editableShares = shares.orEmpty().filter { !it.isFile && it.canEdit }
        val currentShare = editableShares.firstOrNull { it.rootId == controller.browseRootId }
        val currentDestination = if (currentShare != null && controller.browsePath.isNotBlank()) {
            ShareDestination(
                key = "${currentShare.rootId}:${controller.browsePath}",
                rootId = currentShare.rootId,
                dirPath = controller.browsePath,
                title = "Current folder",
                subtitle = "${currentShare.name} / ${controller.browsePath.split('/').filter { it.isNotBlank() }.joinToString(" / ")}",
            )
        } else {
            null
        }
        val destinations = listOfNotNull(currentDestination) + editableShares.map { share ->
            ShareDestination(
                key = "${share.rootId}:",
                rootId = share.rootId,
                dirPath = "",
                title = share.name,
                subtitle = "Top of this shared folder",
            )
        }
        val distinctDestinations = destinations.distinctBy { it.key }
        val destinationKeys = distinctDestinations.joinToString("|") { it.key }
        LaunchedEffect(batchId, destinationKeys) {
            if (selectedKey !in distinctDestinations.map { it.key }) {
                selectedKey = distinctDestinations.firstOrNull()?.key
            }
        }
        val selected = distinctDestinations.firstOrNull { it.key == selectedKey }
        val totalBytes = batch.sumOf { it.sizeBytes.coerceAtLeast(0) }

        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                // The sheet measures itself against the full screen height,
                // but the gesture bar still owns the bottom strip: without
                // the inset the actions render beneath it and read as cut
                // off until the sheet is swiped.
                .navigationBarsPadding()
                .padding(bottom = 28.dp),
        ) {
            Text(
                if (batch.size == 1) "Shared file received" else "Shared files received",
                style = MaterialTheme.typography.headlineSmall,
                color = DocColors.Foreground,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Copied privately on this phone. Choose where it should be created on your PC; nothing is claimed as created until the PC confirms.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
            )
            Spacer(Modifier.height(14.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(DocRadii.lg))
                    .background(DocColors.Background)
                    .border(1.dp, DocColors.Border, RoundedCornerShape(DocRadii.lg))
                    .padding(14.dp),
            ) {
                Text(
                    if (batch.size == 1) {
                        "${batch.first().name} · ${StoragePolicy.formatBytes(batch.first().sizeBytes)}"
                    } else {
                        "${batch.size} files · ${StoragePolicy.formatBytes(totalBytes)}"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = DocColors.Foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (batch.size > 1) {
                    Spacer(Modifier.height(6.dp))
                    batch.take(4).forEach { row ->
                        Text(
                            breakingName(row.name),
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (batch.size > 4) {
                        Text(
                            "+ ${batch.size - 4} more",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                        )
                    }
                }
                if (controller.incomingSharePreparing) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Another share is still being copied safely in the background.",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Faint,
                    )
                }
            }

            val problem = controller.incomingShareProblem
            if (problem != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Not received:\n$problem",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Warning,
                )
            }

            Spacer(Modifier.height(16.dp))
            SectionLabel("Destination on your PC")
            when {
                shares == null -> Text(
                    "Finding shared folders…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DocColors.Muted,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
                distinctDestinations.isEmpty() -> Text(
                    if (controller.host == null) {
                        "Pair with your PC before choosing a destination. The received copy stays private on this phone."
                    } else {
                        "No editable shared folder is available. Ask Windows to share a folder with editing access; the received copy stays private here."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = DocColors.Muted,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    distinctDestinations.forEach { destination ->
                        val active = destination.key == selectedKey
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(DocRadii.md))
                                .background(if (active) DocColors.AccentSoft else DocColors.Background)
                                .border(
                                    1.dp,
                                    if (active) DocColors.Accent else DocColors.Border,
                                    RoundedCornerShape(DocRadii.md),
                                )
                                .pressable(
                                    label = "Choose ${destination.title}",
                                    onClick = { selectedKey = destination.key },
                                )
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = active, onClick = null)
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    destination.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = DocColors.Foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    destination.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DocColors.Muted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            PrimaryButton(
                if (controller.incomingShareBusy) "Saving…" else "Queue for PC",
                modifier = Modifier.fillMaxWidth(),
                enabled = selected != null && !controller.incomingShareBusy,
                icon = DocIconKind.Cloud,
            ) {
                val destination = selected ?: return@PrimaryButton
                controller.queueIncomingShare(
                    batchId,
                    destination.rootId,
                    destination.dirPath,
                    editableShares.firstOrNull { it.rootId == destination.rootId }?.name ?: destination.title,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                QuietButton("Not now", enabled = !controller.incomingShareBusy) {
                    controller.hideIncomingShareBatch(batchId)
                }
                QuietButton("Discard", enabled = !controller.incomingShareBusy, destructive = true) {
                    confirmDiscard = true
                }
            }
        }

        if (confirmDiscard) {
            ConfirmDialog(
                title = if (batch.size == 1) "Discard shared copy?" else "Discard shared copies?",
                body = "The private copy staged on this phone will be permanently removed. No PC operation has been created yet.",
                confirmLabel = "Discard",
                destructive = true,
                onConfirm = { controller.discardIncomingShareBatch(batchId) },
                onDismiss = { confirmDiscard = false },
            )
        }
    }
}


/**
 * "Not now" must never make staged bytes unreachable. This quiet strip keeps a
 * hidden share inbox visible until the person either chooses a destination or
 * explicitly discards it.
 */
@Composable
fun IncomingShareStrip(controller: AppController) {
    val hidden = controller.hiddenIncomingShareBatches()
    val firstBatchId = controller.incomingShares.firstOrNull { it.batchId in hidden }?.batchId ?: return
    val rows = controller.incomingShares.filter { it.batchId == firstBatchId }
    val batchId = firstBatchId
    val count = rows.size
    Row(
        Modifier
            .fillMaxWidth()
            .background(DocColors.Elevated)
            .pressable(label = "Choose destination for shared files", onClick = {
                controller.revealIncomingShareBatch(batchId)
            })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DocIcon(DocIconKind.Cloud, DocColors.Accent, size = 17.dp)
        Spacer(Modifier.width(9.dp))
        Text(
            if (count == 1) {
                "1 shared file is waiting for a PC destination"
            } else {
                "$count shared files are waiting for PC destinations"
            },
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Foreground,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "Choose",
            style = MaterialTheme.typography.labelLarge,
            color = DocColors.Accent,
        )
    }
}
