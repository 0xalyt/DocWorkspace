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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.ConflictEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Conflicts, written for a person rather than for a protocol. Both versions
 * exist at once; nothing is merged or dropped until the user chooses, and each
 * choice says exactly what happens to the other side.
 */
@Composable
fun ConflictsScreen(controller: AppController) {
    val repo = controller.repo
    val scope = rememberCoroutineScope()
    var conflicts by remember { mutableStateOf<List<ConflictEntity>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var phoneExpanded by remember { mutableStateOf<String?>(null) }
    var hostExpanded by remember { mutableStateOf<String?>(null) }
    var hostPreviews by remember { mutableStateOf(emptyMap<String, String>()) }
    var hostPreviewErrors by remember { mutableStateOf(emptyMap<String, String>()) }
    var hostPreviewLoading by remember { mutableStateOf(emptySet<String>()) }
    var confirmAction by remember { mutableStateOf<Pair<ConflictEntity, String>?>(null) }

    suspend fun reload() {
        conflicts = withContext(Dispatchers.IO) { repo.conflicts() }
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
                            "Your edit is saved as a separate file on your PC. The PC version stays as the document."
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
                controller.setNotice("Decision saved", it, Tone.SUCCESS)
            }.onFailure {
                controller.setNotice("Still unresolved", it.message ?: "Try again", Tone.DANGER)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            eyebrow = "Needs you",
            title = "Conflicts",
            subtitle = if (conflicts.isEmpty()) {
                "Nothing needs a decision"
            } else {
                "${conflicts.size} document${if (conflicts.size == 1) "" else "s"} changed in two places"
            },
            trailing = { QuietButton("Refresh") { scope.launch { reload() } } },
        )

        if (loading) {
            SkeletonRows(rows = 3)
            return@Column
        }

        if (conflicts.isEmpty()) {
            EmptyState(
                icon = DocIconKind.Check,
                title = "Nothing to review",
                body = "If the same document changes on your phone and your PC, both versions are kept and this is where you choose between them.",
                actionLabel = "Back to browsing",
                onAction = { controller.selectTab(Tab.BROWSE) },
            )
            return@Column
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(conflicts, key = { it.id }) { conflict ->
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
            item(key = "footer") {
                Text(
                    "DocWorkspace never merges documents for you. Both versions stay intact until you decide.",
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
                        conflict.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                        maxLines = 1,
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

            Spacer(Modifier.height(12.dp))
            VersionPanel(
                label = "On this phone",
                detail = "Your edit · revision ${conflict.localBaseRev}",
                tone = DocColors.AccentSoft,
                dot = DocColors.Accent,
                preview = if (phoneExpanded) conflict.localContent.take(1200) else null,
                onToggle = onTogglePhonePreview,
                expanded = phoneExpanded,
                toggleLabel = "Preview your version",
            )
            Spacer(Modifier.height(8.dp))
            VersionPanel(
                label = "On the PC",
                detail = "Newer copy · revision ${conflict.hostRev}",
                tone = DocColors.Subtle,
                dot = DocColors.Muted,
                preview = when {
                    !hostExpanded -> null
                    hostPreview != null -> hostPreview.take(1200)
                    hostPreviewError != null -> hostPreviewError
                    else -> null
                },
                previewIsError = hostExpanded && hostPreviewError != null,
                previewLoading = hostExpanded && hostPreviewLoading,
                onToggle = onToggleHostPreview,
                onRetryPreview = onRetryHostPreview,
                expanded = hostExpanded,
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
                    title = "Keep both",
                    detail = "Your edit is saved as a separate file on your PC.",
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
