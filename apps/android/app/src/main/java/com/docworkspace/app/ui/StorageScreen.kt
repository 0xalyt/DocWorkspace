package com.docworkspace.app.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.Repository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val QUOTA_CHOICES = listOf(
    "256 MB" to 256L * 1024 * 1024,
    "512 MB" to 512L * 1024 * 1024,
    "1 GB" to 1024L * 1024 * 1024,
    "2 GB" to 2048L * 1024 * 1024,
)

/**
 * Storage, described in the terms people actually think in: what is kept,
 * what can be removed, and what must never be removed. Drafts and offline
 * documents are named as protected rather than counted as "used space".
 */
@Composable
fun StorageScreen(controller: AppController) {
    BackHandler { controller.selectTab(Tab.SETTINGS) }
    val repo = controller.repo
    val scope = rememberCoroutineScope()
    var stats by remember { mutableStateOf<Repository.StorageStats?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var confirmClean by remember { mutableStateOf(false) }
    var deleteCopy by remember { mutableStateOf<File?>(null) }
    var deletePartial by remember { mutableStateOf<FileStore.PartialDownload?>(null) }

    suspend fun reload() {
        stats = withContext(Dispatchers.IO) { repo.storageStats() }
        loading = false
    }

    LaunchedEffect(Unit) { reload() }

    fun setQuota(bytes: Long) {
        scope.launch {
            withContext(Dispatchers.IO) { repo.setQuota(bytes) }
            reload()
        }
    }

    fun clean() {
        val current = stats ?: return
        busy = true
        scope.launch {
            val freed = withContext(Dispatchers.IO) { repo.evictToFree(current.used) }
            busy = false
            reload()
            controller.setNotice(
                if (freed > 0) "Space reclaimed" else "Nothing to clean",
                if (freed > 0) {
                    "Removed ${StoragePolicy.formatBytes(freed)} of cached files. Documents you kept offline and unsent edits were left alone."
                } else {
                    "Every cached file is either kept offline or has an edit waiting to sync, so nothing was removed."
                },
                if (freed > 0) Tone.SUCCESS else Tone.INFO,
            )
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenHeader(
            title = "Storage",
            subtitle = "Only what you choose stays on this phone",
            trailing = {
                QuietButton("Done") { controller.selectTab(Tab.SETTINGS) }
            },
        )

        val current = stats
        if (loading || current == null) {
            Text(
                "Measuring…",
                style = MaterialTheme.typography.bodyMedium,
                color = DocColors.Muted,
                modifier = Modifier.padding(20.dp),
            )
            return@Column
        }

        val fraction = if (current.quota > 0) current.used.toFloat() / current.quota else 0f

        Column(
            Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CardSurface(padding = 0, flat = true) {
                Column {
                    Text(
                        "ON THIS PHONE",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
                        color = DocColors.Faint,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            StoragePolicy.formatBytes(current.used),
                            style = MaterialTheme.typography.displayMedium,
                            color = DocColors.Foreground,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "of ${StoragePolicy.formatBytes(current.quota)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Muted,
                            modifier = Modifier.padding(bottom = 5.dp),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Meter(
                        fraction,
                        if (fraction > 0.9f) DocColors.Danger else null,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${StoragePolicy.formatBytes(current.free)} free on the device · downloads are refused before they would cross your limit",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Faint,
                    )
                }
            }

            SectionLabel("What takes space")
            CardSurface(padding = 0, flat = true) {
                Column {
                    BreakdownRow(
                        title = "Kept offline",
                        detail = "Available without your PC. Never removed automatically.",
                        bytes = current.offline,
                        color = DocColors.Success,
                    )
                    DividerLine()
                    BreakdownRow(
                        title = "Drafts and unsent edits",
                        detail = "Drafts, queued edits and external editing copies. Never removed automatically.",
                        bytes = current.journal,
                        color = DocColors.Warning,
                    )
                    DividerLine()
                    BreakdownRow(
                        title = "Cached copies",
                        detail = "Opened recently. Safe to remove — they download again from the PC.",
                        bytes = current.cache,
                        color = DocColors.Accent,
                    )
                    if (current.partialBytes > 0) {
                        DividerLine()
                        BreakdownRow(
                            title = "Interrupted downloads",
                            detail = "Partial bytes kept so large downloads can resume.",
                            bytes = current.partialBytes,
                            color = DocColors.Warning,
                        )
                    }
                    if (current.copies.isNotEmpty()) {
                        DividerLine()
                        BreakdownRow(
                            title = "Ruled-out versions",
                            detail = "Files you kept when resolving a conflict. Delete them when you no longer need them.",
                            bytes = current.copies.sumOf { it.length() },
                            color = DocColors.Muted,
                        )
                    }
                }
            }

            DividerLine()

            CardSurface(padding = 0, flat = true) {
                Column {
                    Text(
                        "Storage limit",
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "The ceiling for documents this app keeps. Your other apps can still use the rest of the device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        QUOTA_CHOICES.forEach { (label, bytes) ->
                            Chip(
                                text = label,
                                active = current.quota == bytes,
                                onClick = { setQuota(bytes) },
                            )
                        }
                    }
                }
            }

            DividerLine()

            CardSurface(padding = 0, flat = true) {
                Column {
                    Text(
                        "Remove cached copies",
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (current.cache > 0) {
                            "Frees up to ${StoragePolicy.formatBytes(current.cache)}. Documents kept offline and unsent edits are not touched."
                        } else {
                            "There is nothing cached to remove right now."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                    )
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton(
                        text = if (busy) "Removing…" else "Remove cached copies",
                        enabled = !busy && current.cache > 0,
                        onClick = { confirmClean = true },
                    )
                }
            }

            if (current.partials.isNotEmpty()) {
                SectionLabel("Interrupted downloads")
                CardSurface(padding = 0, flat = true) {
                    Column {
                        current.partials.forEach { partial ->
                            val stamp = SimpleDateFormat("d MMM, HH:mm", Locale.US)
                                .format(Date(partial.lastModified))
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        partial.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = DocColors.Foreground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val progressText = if (partial.totalBytes > 0) {
                                        "${StoragePolicy.formatBytes(partial.confirmedBytes)} confirmed of ${StoragePolicy.formatBytes(partial.totalBytes)}"
                                    } else {
                                        "${StoragePolicy.formatBytes(partial.bytes)} on phone"
                                    }
                                    val occupied = StoragePolicy.formatBytes(partial.bytes + partial.progressFile.length())
                                    Text(
                                        progressText + " · " + if (partial.resumable) "can resume" else "not resumable",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = DocColors.Faint,
                                    )
                                    Text(
                                        "$occupied stored · $stamp",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = DocColors.Faint,
                                    )
                                }
                                Text(
                                    "Delete",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = DocColors.Danger,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(9.dp))
                                        .pressable(label = "Delete interrupted download ${partial.displayName}", onClick = { deletePartial = partial })
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                            if (partial != current.partials.last()) DividerLine()
                        }
                    }
                }
            }

            if (current.copies.isNotEmpty()) {
                SectionLabel("Kept from conflicts")
                CardSurface(padding = 0, flat = true) {
                    Column {
                        current.copies.forEach { file ->
                            val stamp = SimpleDateFormat("d MMM, HH:mm", Locale.US)
                                .format(Date(file.lastModified()))
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        breakingName(file.name),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = DocColors.Foreground,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "$stamp · ${StoragePolicy.formatBytes(file.length())}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = DocColors.Faint,
                                    )
                                }
                                Text(
                                    "Delete",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = DocColors.Danger,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(9.dp))
                                        .pressable(label = "Delete ${file.name}", onClick = { deleteCopy = file })
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                            if (file != current.copies.last()) DividerLine()
                        }
                    }
                }
            }

            Text(
                "Nothing is removed behind your back. Cleanup only touches cached copies you did not choose to keep.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(20.dp))
        }
    }

    if (confirmClean) {
        ConfirmDialog(
            title = "Remove cached copies?",
            body = "Cached copies that are not kept offline and have no unsent edits will be deleted. They can be downloaded again while your PC is reachable.",
            confirmLabel = "Remove",
            destructive = true,
            onConfirm = { clean() },
            onDismiss = { confirmClean = false },
        )
    }

    val copy = deleteCopy
    if (copy != null) {
        ConfirmDialog(
            title = "Delete this version?",
            body = "${copy.name} will be removed from this phone. This cannot be undone.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { repo.deleteLocalCopy(copy) }
                    deleteCopy = null
                    reload()
                }
            },
            onDismiss = { deleteCopy = null },
        )
    }

    val partial = deletePartial
    if (partial != null) {
        ConfirmDialog(
            title = "Delete interrupted download?",
            body = "${partial.displayName} is still safe on the PC. Only the partial bytes on this phone are removed; a later download starts again.",
            confirmLabel = "Delete partial",
            destructive = true,
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { repo.deletePartialDownload(partial) }
                    deletePartial = null
                    reload()
                }
            },
            onDismiss = { deletePartial = null },
        )
    }
}

@Composable
private fun BreakdownRow(
    title: String,
    detail: String,
    bytes: Long,
    color: Color,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 5.dp)
                .size(8.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(color),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = DocColors.Foreground)
            Spacer(Modifier.height(1.dp))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = DocColors.Muted)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            StoragePolicy.formatBytes(bytes),
            style = MaterialTheme.typography.labelMedium,
            color = DocColors.Muted,
        )
    }
}
