package com.docworkspace.app.ui

import androidx.compose.foundation.background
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
import java.text.NumberFormat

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
                "Verified copies open without a connection.",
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
                    Spacer(Modifier.height(14.dp))
                    DividerLine()
                    ModeChoice(
                        title = "Download what is missing",
                        detail = "One pass. New PC files stay there until you ask again.",
                        icon = DocIconKind.Cloud,
                        primary = true,
                        onClick = { onStart(MirrorEngine.MODE_ONCE) },
                    )
                    DividerLine()
                    ModeChoice(
                        title = "Keep it in sync",
                        detail = "New PC files arrive on later syncs.",
                        icon = DocIconKind.Sync,
                        primary = false,
                        onClick = { onStart(MirrorEngine.MODE_KEEP) },
                    )
                    DividerLine()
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
                        if (job.state != MirrorEngine.STATE_CANCELLED) {
                            QuietButton("Stop keeping", onClick = onStop)
                        }
                    }
                    if (job.state == MirrorEngine.STATE_CANCELLED) {
                        Spacer(Modifier.height(6.dp))
                        QuietButton("Hide this stopped copy", onClick = onForget)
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
                "Phone edits are never overwritten. Storage is checked before every file.",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Faint,
            )
        }
    }
}

@Composable
private fun PlanSummary(plan: MirrorEngine.Plan) {
    val missing = plan.pending.size
    val numbers = NumberFormat.getIntegerInstance()
    Column(Modifier.fillMaxWidth()) {
        Text(
            if (missing == 0) "ALREADY HERE" else "TO DOWNLOAD",
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
            color = DocColors.Faint,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                if (missing == 0) "All set" else numbers.format(missing),
                style = MaterialTheme.typography.headlineMedium,
                color = DocColors.Foreground,
            )
            if (missing > 0) {
                Spacer(Modifier.width(7.dp))
                Text(
                    if (missing == 1) "file" else "files",
                    style = MaterialTheme.typography.titleMedium,
                    color = DocColors.Muted,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                StoragePolicy.formatBytes(plan.pendingBytes),
                style = MaterialTheme.typography.titleMedium,
                color = DocColors.Accent,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "${numbers.format(plan.files.size)} on the PC · ${numbers.format(plan.present)} here already · " +
                "${StoragePolicy.formatBytes(plan.totalBytes)} in total",
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Faint,
        )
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

@Composable
private fun ModeChoice(
    title: String,
    detail: String,
    icon: DocIconKind,
    primary: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .pressable(label = title, onClick = onClick)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(
                icon,
                if (primary) DocColors.Accent else DocColors.Muted,
                size = 21.dp,
                strokeWidth = 1.8f,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = DocColors.Foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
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
private fun JobProgress(job: MirrorEntity) {
    val fraction = MirrorProgress.fraction(job.bytesDone, job.bytesTotal, job.done, job.total)
    val percent = (fraction * 100).toInt()
    val done = job.state != MirrorEngine.STATE_RUNNING && job.state != MirrorEngine.STATE_QUEUED && job.state != MirrorEngine.STATE_PAUSED
    Column(Modifier.fillMaxWidth()) {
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
                    run {
                        val active = job.state == MirrorEngine.STATE_RUNNING ||
                            job.state == MirrorEngine.STATE_QUEUED ||
                            job.state == MirrorEngine.STATE_PAUSED
                        val remaining = MirrorProgress.remainingFiles(job.done, job.total)
                        if (active && job.total > 0) {
                            if (remaining > 0) {
                                val noun = if (remaining == 1) "file" else "files"
                                "${NumberFormat.getIntegerInstance().format(remaining)} $noun left to copy"
                            } else {
                                "Finishing the copy"
                            }
                        } else {
                            "${NumberFormat.getIntegerInstance().format(job.done)} of ${NumberFormat.getIntegerInstance().format(job.total)} files"
                        }
                    },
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
            run {
                val active = job.state == MirrorEngine.STATE_RUNNING ||
                    job.state == MirrorEngine.STATE_QUEUED ||
                    job.state == MirrorEngine.STATE_PAUSED
                if (active && job.bytesTotal > 0) {
                    "${StoragePolicy.formatBytes(MirrorProgress.remainingBytes(job.bytesDone, job.bytesTotal))} left"
                } else {
                    "${StoragePolicy.formatBytes(job.bytesDone)} of ${StoragePolicy.formatBytes(job.bytesTotal)}"
                }
            },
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
            .pressable(label = "Offline copy details", onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 10.dp),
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
                    MirrorEngine.STATE_QUEUED -> {
                        val remaining = MirrorProgress.remainingFiles(job.done, job.total)
                        if (remaining > 0) {
                            val noun = if (remaining == 1) "file" else "files"
                            "Waiting to copy ${NumberFormat.getIntegerInstance().format(remaining)} $noun to this phone"
                        } else {
                            "Offline copy waiting to start"
                        }
                    }
                    MirrorEngine.STATE_RUNNING -> {
                        val remaining = MirrorProgress.remainingFiles(job.done, job.total)
                        if (remaining > 0) {
                            val noun = if (remaining == 1) "file" else "files"
                            "Copying ${NumberFormat.getIntegerInstance().format(remaining)} $noun to this phone"
                        } else {
                            "Finishing offline copy"
                        }
                    }
                    MirrorEngine.STATE_PAUSED -> "Offline copy paused"
                    MirrorEngine.STATE_CANCELLED -> "Offline copy stopped"
                    else -> "${NumberFormat.getIntegerInstance().format(job.done)} files from $scopeName available offline"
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
    DividerLine()
}
