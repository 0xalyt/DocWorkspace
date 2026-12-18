package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.docworkspace.app.core.MirrorProgress
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.data.MirrorEntity
import com.docworkspace.app.sync.MirrorEngine

/**
 * The one place a share or folder scope becomes available on the phone.
 *
 * It answers three questions in this order: what is on the PC, what this phone
 * is missing, and what happens after the first copy. Both modes are honest
 * about cost before anything is downloaded — no silent multi-gigabyte transfer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareSyncSheet(
    rootName: String,
    dirPath: String,
    job: MirrorEntity?,
    plan: MirrorEngine.Plan?,
    planning: Boolean,
    onDismiss: () -> Unit,
    onStart: (mode: String) -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onForget: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Material's initial compact anchor can hide the primary action below the
    // fold on a phone-sized sheet. This sheet is opened deliberately, so start
    // at its full height rather than making the person guess that it scrolls.
    LaunchedEffect(sheetState) { sheetState.expand() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DocColors.Elevated,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 30.dp),
        ) {
            Text(
                "OFFLINE COPY",
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.3.sp),
                color = DocColors.Faint,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (dirPath.isBlank()) {
                    "Keep $rootName on this phone"
                } else {
                    "Keep ${dirPath.substringAfterLast('/')} on this phone"
                },
                style = MaterialTheme.typography.displaySmall,
                color = DocColors.Foreground,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                (if (dirPath.isBlank()) "The whole share" else "Everything in $dirPath") +
                    ". Each file is verified against the PC before it counts, so what you see here" +
                    " opens on a plane with no connection.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
            )
            Spacer(Modifier.height(18.dp))

            when {
                planning -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DocIcon(DocIconKind.Cloud, DocColors.Accent, size = 18.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (dirPath.isBlank()) {
                                "Asking your PC what is in this share…"
                            } else {
                                "Asking your PC what is in this folder…"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = DocColors.Muted,
                        )
                    }
                }

                plan != null -> {
                    PlanSummary(plan)
                    Spacer(Modifier.height(16.dp))
                    ModeChoice(
                        title = "Download what is missing",
                        detail = "One pass, then it stops. New files on the PC stay on the PC until you ask again.",
                        icon = DocIconKind.Cloud,
                        primary = true,
                        onClick = { onStart(MirrorEngine.MODE_ONCE) },
                    )
                    Spacer(Modifier.height(8.dp))
                    ModeChoice(
                        title = "Keep it in sync",
                        detail = "New files created on the PC arrive on their own, a few at a time, on every sync.",
                        icon = DocIconKind.Sync,
                        primary = false,
                        onClick = { onStart(MirrorEngine.MODE_KEEP) },
                    )
                }

                job != null -> {
                    JobProgress(job)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        when (job.state) {
                            MirrorEngine.STATE_PAUSED -> PrimaryButton(
                                text = "Resume",
                                icon = DocIconKind.Sync,
                                onClick = onResume,
                            )
                            MirrorEngine.STATE_RUNNING, MirrorEngine.STATE_QUEUED -> QuietButton("Pause", onClick = onPause)
                            else -> PrimaryButton(
                                text = "Bring new files",
                                icon = DocIconKind.Cloud,
                                onClick = onResume,
                            )
                        }
                        QuietButton(
                            if (job.state == MirrorEngine.STATE_CANCELLED) "Forget this offline copy" else "Stop keeping",
                            onClick = onStop,
                        )
                    }
                    if (job.state == MirrorEngine.STATE_CANCELLED) {
                        Spacer(Modifier.height(6.dp))
                        QuietButton("Remove the saved setting", onClick = onForget)
                    }
                }

                else -> {
                    Text(
                        "This share could not be read right now. It is not a storage problem — " +
                            "the PC was not reachable from here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = DocColors.Warning,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        QuietButton("Close", onClick = onDismiss)
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            DividerLine()
            Spacer(Modifier.height(12.dp))
            Text(
                "Files you have edited here, or are still saving, are never replaced by a download. " +
                    "Your storage limit is checked before every file.",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Faint,
            )
        }
    }
}

@Composable
private fun PlanSummary(plan: MirrorEngine.Plan) {
    val missing = plan.pending.size
    val shape = RoundedCornerShape(DocRadii.xl)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(DocColors.Inset)
            .padding(horizontal = 18.dp, vertical = 18.dp),
    ) {
        Text(
            if (missing == 0) "ALREADY HERE" else "TO DOWNLOAD",
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
            color = DocColors.Faint,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                if (missing == 0) "All set" else "$missing",
                style = MaterialTheme.typography.displayMedium,
                color = DocColors.Foreground,
            )
            if (missing > 0) {
                Spacer(Modifier.width(8.dp))
                Text(
                    if (missing == 1) "file" else "files",
                    style = MaterialTheme.typography.titleMedium,
                    color = DocColors.Muted,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                StoragePolicy.formatBytes(plan.pendingBytes),
                style = MaterialTheme.typography.titleLarge,
                color = DocColors.Accent,
                modifier = Modifier.padding(bottom = 3.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            PlanFact("${plan.files.size}", "on the PC")
            PlanFact(StoragePolicy.formatBytes(plan.totalBytes), "in total")
            PlanFact("${plan.present}", "here already")
        }
        if (plan.pendingBytes > plan.roomBytes) {
            Spacer(Modifier.height(8.dp))
            Text(
                "This phone can take ${StoragePolicy.formatBytes(plan.roomBytes)} more. " +
                    "Free up ${StoragePolicy.formatBytes(plan.pendingBytes - plan.roomBytes)}, " +
                    "or raise the storage limit in Settings, before the whole share fits.",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Warning,
            )
        }
        if (plan.truncated) {
            Spacer(Modifier.height(6.dp))
            Text(
                "The PC listed the first 5,000 files in this scope. Anything beyond that needs a smaller folder.",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Warning,
            )
        }
        if (plan.unindexed > 0) {
            Spacer(Modifier.height(6.dp))
            Text(
                "${plan.unindexed} files are not indexed on the PC yet, so they cannot be copied.",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Warning,
            )
        }
    }
}

/** Two big choice cards, not a menu: the cost is already stated above, so the
 * only decision left is one pass or continuous. */
@Composable
private fun ModeChoice(
    title: String,
    detail: String,
    icon: DocIconKind,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(DocRadii.xl)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(DocColors.Elevated)
            .border(
                1.dp,
                if (primary) DocColors.Accent.copy(alpha = 0.35f) else DocColors.Border,
                shape,
            )
            .pressable(label = title, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(DocRadii.md))
                .background(if (primary) DocColors.Accent else DocColors.Subtle),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(
                icon,
                if (primary) DocColors.OnAccent else DocColors.Muted,
                size = 20.dp,
                strokeWidth = 1.8f,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = DocColors.Foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
            )
        }
        Spacer(Modifier.width(10.dp))
        DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 16.dp)
    }
}

@Composable
private fun PlanFact(value: String, label: String) {
    Column {
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            color = DocColors.Foreground,
            maxLines = 1,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = DocColors.Faint,
            maxLines = 1,
        )
    }
}

@Composable
private fun JobProgress(job: MirrorEntity) {
    val fraction = MirrorProgress.fraction(job.bytesDone, job.bytesTotal, job.done, job.total)
    val percent = (fraction * 100).toInt()
    val done = job.state != MirrorEngine.STATE_RUNNING && job.state != MirrorEngine.STATE_QUEUED && job.state != MirrorEngine.STATE_PAUSED
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DocRadii.xl))
            .background(DocColors.Inset)
            .padding(horizontal = 18.dp, vertical = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    when (job.state) {
                        MirrorEngine.STATE_QUEUED -> "Waiting to start"
                        MirrorEngine.STATE_RUNNING -> "Downloading"
                        MirrorEngine.STATE_PAUSED -> "Paused"
                        MirrorEngine.STATE_CANCELLED -> "Stopped"
                        else -> if (job.mode == MirrorEngine.MODE_KEEP) "Staying in sync" else "Saved here"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = DocColors.Foreground,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${job.done} of ${job.total} files",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
            }
            Text(
                "$percent%",
                style = MaterialTheme.typography.headlineMedium,
                color = if (done) DocColors.Success else DocColors.Accent,
            )
        }
        Spacer(Modifier.height(12.dp))
        ProgressTrack(fraction, active = job.state == MirrorEngine.STATE_RUNNING || job.state == MirrorEngine.STATE_QUEUED)
        Spacer(Modifier.height(8.dp))
        Text(
            "${StoragePolicy.formatBytes(job.bytesDone)} of ${StoragePolicy.formatBytes(job.bytesTotal)}",
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Muted,
        )
        if (!job.message.isNullOrBlank()) {
            Text(
                job.message.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
            )
        }
        if (job.skipped > 0) {
            Text(
                "${job.skipped} skipped — unavailable or not safely readable",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Faint,
            )
        }
    }
}

/** Thin progress bar; no Material indicator so the width animates with the data. */
@Composable
fun ProgressTrack(fraction: Float, active: Boolean) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(DocColors.Subtle),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(3.dp))
                .background(if (active) DocColors.Accent else DocColors.Success),
        )
    }
}

/**
 * A single quiet line under the header. It appears only when the share is
 * being kept, so the daily screen stays unchanged for everyone else.
 */
@Composable
fun MirrorStrip(job: MirrorEntity, onOpen: () -> Unit) {
    val fraction = MirrorProgress.fraction(job.bytesDone, job.bytesTotal, job.done, job.total)
    val scopeName = if (job.dirPath.isBlank()) job.rootName else job.dirPath.substringAfterLast('/')
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(DocRadii.md))
            .background(DocColors.Inset)
            .pressable(label = "Offline copy details", onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DocIcon(
            if (job.state == MirrorEngine.STATE_PAUSED) DocIconKind.Cloud else DocIconKind.Sync,
            if (job.state == MirrorEngine.STATE_PAUSED) DocColors.Warning else DocColors.Accent,
            size = 17.dp,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                when (job.state) {
                    MirrorEngine.STATE_QUEUED -> if (job.total > 0) "Waiting to bring ${job.total} files to this phone" else "Offline copy waiting to start"
                    MirrorEngine.STATE_RUNNING -> "Bringing ${job.total} files to this phone"
                    MirrorEngine.STATE_PAUSED -> "Offline copy paused"
                    MirrorEngine.STATE_CANCELLED -> "Offline copy stopped"
                    else -> "${job.done} files from $scopeName available offline"
                },
                style = MaterialTheme.typography.labelLarge,
                color = DocColors.Foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(5.dp))
            ProgressTrack(fraction, active = job.state == MirrorEngine.STATE_RUNNING || job.state == MirrorEngine.STATE_QUEUED)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            "${(fraction * 100).toInt()}%",
            style = MaterialTheme.typography.labelSmall,
            color = DocColors.Faint,
        )
        DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 15.dp)
    }
}
