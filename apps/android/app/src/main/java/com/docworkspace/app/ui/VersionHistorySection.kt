package com.docworkspace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.core.VersionPreviewPolicy
import com.docworkspace.app.net.VersionContentDto
import com.docworkspace.app.net.VersionDto
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun versionTime(at: Long): String =
    if (at <= 0) {
        "time unknown"
    } else {
        SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(at))
    }

/**
 * Shared version recovery list for file details and the open editor. The list
 * is deliberately small: a person is usually looking for the last good copy,
 * not administering a backup system.
 * Preview is offered only where the format can honestly be shown as text;
 * restore remains available for binary formats because the PC verifies the
 * snapshot bytes rather than parsing them.
 */
@Composable
internal fun VersionHistorySection(
    historyKey: String,
    versions: List<VersionDto>?,
    snapshotMaxBytes: Long,
    currentSize: Long,
    loadError: String?,
    preview: VersionContentDto?,
    previewFor: String,
    message: String?,
    busy: String,
    canWrite: Boolean,
    canPreview: Boolean,
    monospacePreview: Boolean,
    onPreview: (VersionDto) -> Unit,
    onRestore: (VersionDto) -> Unit,
) {
    Spacer(Modifier.height(14.dp))
    Text(
        "Version history",
        style = MaterialTheme.typography.labelSmall,
        color = DocColors.Muted,
    )
    Spacer(Modifier.height(6.dp))
    when {
        versions == null -> Text(
            "Checking the PC…",
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Faint,
        )

        loadError != null -> Text(
            loadError,
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Warning,
        )

        versions.isEmpty() -> Text(
            if (snapshotMaxBytes > 0 && currentSize > snapshotMaxBytes) {
                "No earlier versions are available. Ordinary edit snapshots are kept only up to ${StoragePolicy.formatBytes(snapshotMaxBytes)}, so this large file is not protected by version history."
            } else {
                "No earlier versions yet. The PC keeps one when a document is saved or removed."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (snapshotMaxBytes > 0 && currentSize > snapshotMaxBytes) DocColors.Warning else DocColors.Faint,
        )

        else -> Column {
            var showAll by remember(historyKey) { mutableStateOf(false) }
            val visibleVersions = if (showAll) versions else versions.take(4)
            visibleVersions.forEachIndexed { index, version ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Revision ${version.rev}",
                                style = MaterialTheme.typography.titleSmall,
                                color = DocColors.Foreground,
                            )
                            if (index == 0) {
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    "Latest",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DocColors.Faint,
                                )
                            }
                        }
                        Spacer(Modifier.height(1.dp))
                        Text(
                            listOf(
                                StoragePolicy.formatBytes(version.size),
                                versionTime(version.createdAt),
                                version.deviceName.ifBlank { "Unknown device" },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (canPreview) {
                        val open = previewFor == version.versionId && preview != null
                        Text(
                            if (open) "Hide" else "Preview",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (busy.isEmpty()) DocColors.Accent else DocColors.Faint,
                            modifier = Modifier.pressable(
                                enabled = busy.isEmpty(),
                                label = if (open) "Hide revision ${version.rev}" else "Preview revision ${version.rev}",
                            ) { onPreview(version) },
                        )
                    }
                    if (canWrite) {
                        val previewedMismatch = previewFor == version.versionId &&
                            preview?.matchesRecorded == false
                        val enabled = busy.isEmpty() && !previewedMismatch
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Restore",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (enabled) DocColors.Accent else DocColors.Faint,
                            modifier = Modifier.pressable(
                                enabled = enabled,
                                label = "Restore revision ${version.rev}",
                            ) { onRestore(version) },
                        )
                    }
                }
                if (previewFor == version.versionId && preview != null) {
                    Spacer(Modifier.height(2.dp))
                    if (preview.extracted) {
                        Text(
                            "Text read out of the document — layout is only in the original",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    if (VersionPreviewPolicy.isTruncated(preview.text)) {
                        Text(
                            "First ${String.format(java.util.Locale.US, "%,d", VersionPreviewPolicy.CHARACTER_LIMIT)} characters · complete backup stays on the PC",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .clip(RoundedCornerShape(DocRadii.md))
                            .background(DocColors.Subtle)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            VersionPreviewPolicy.visibleText(preview.text),
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Muted,
                            fontFamily = if (monospacePreview) FontFamily.Monospace else null,
                        )
                    }
                }
                if (index < visibleVersions.lastIndex) DividerLine()
            }
            if (versions.size > 4) {
                Spacer(Modifier.height(2.dp))
                QuietButton(
                    if (showAll) "Show fewer versions" else "Show all ${versions.size} versions",
                ) { showAll = !showAll }
            }
        }
    }
    message?.let {
        Spacer(Modifier.height(6.dp))
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = if (it.startsWith("This backup")) DocColors.Danger else DocColors.Warning,
        )
    }
}
