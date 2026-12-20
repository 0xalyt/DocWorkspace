package com.docworkspace.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.docworkspace.app.core.Capabilities
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.CacheEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The workspace is the home: opening the app means looking into the PC, and
 * what you were doing surfaces where the files already are — not on a separate
 * dashboard behind another tab. This strip is the living edge of the files
 * surface: what you opened here, what moved on the PC there, subordinate to
 * the workspace itself and gone when there is nothing to say.
 */
@Composable
fun WorkspaceRecents(controller: AppController) {
    val repo = controller.repo
    val scope = rememberCoroutineScope()
    var recents by remember { mutableStateOf<List<CacheEntry>>(emptyList()) }
    var pcRecents by remember { mutableStateOf<List<com.docworkspace.app.net.RecentFileDto>>(emptyList()) }
    var recentStates by remember { mutableStateOf<Map<String, DocState>>(emptyMap()) }
    var loaded by remember { mutableStateOf(false) }
    var shareRoots by remember { mutableStateOf<List<com.docworkspace.app.net.RootDto>>(emptyList()) }
    val reloadGeneration = remember { java.util.concurrent.atomic.AtomicInteger() }

    suspend fun reload() {
        val generation = reloadGeneration.incrementAndGet()
        val entries = withContext(Dispatchers.IO) { repo.recentDocuments(4) }
        val states = withContext(Dispatchers.IO) {
            repo.statesFor(entries.map { it.fileId }, entryEvidence = entries)
        }
        val shares = withContext(Dispatchers.IO) { repo.cachedShares() }
        if (generation != reloadGeneration.get()) return
        recents = entries
        recentStates = states
        shareRoots = shares
        loaded = true
        val pcRecentList = repo.pcRecents(8)
        if (generation == reloadGeneration.get() && pcRecentList != null) {
            pcRecents = pcRecentList
        }
    }

    LaunchedEffect(controller.connected, controller.lastSyncedAt) {
        coroutineScope {
            val first = async { reload() }
            first.await()
        }
    }

    if (!loaded || (recents.isEmpty() && pcRecents.isEmpty())) return

    fun openInWorkspace(fileId: String, rootId: String, relPath: String, name: String, size: Long, rev: Long, cachedPath: String?) {
        val capability = Capabilities.forName(name)
        val root = shareRoots.find { it.rootId == rootId }
        val editable = (root?.canEdit ?: false) && Capabilities.canEditInApp(capability, size)
        if (editable && capability in com.docworkspace.app.net.EntryDto.TEXT_CAPABILITIES) {
            scope.launch {
                val existing = cachedPath?.let { java.io.File(it) }
                val usable = existing != null && existing.isFile
                val ready = if (usable) true else {
                    val result = withContext(Dispatchers.IO) {
                        repo.download(
                            fileId = fileId,
                            rootId = rootId,
                            relPath = relPath,
                            name = name,
                            expectedSize = size,
                            pin = false,
                            onProgress = {},
                        )
                    }
                    if (!result.success) {
                        controller.setNotice(
                            "Could not open",
                            result.message ?: "The document could not be downloaded.",
                            Tone.DANGER,
                        )
                    }
                    result.success
                }
                if (ready) {
                    controller.openEditor(
                        EditTarget(
                            fileId = fileId,
                            name = name,
                            rootId = rootId,
                            relPath = relPath,
                            editable = editable,
                            capability = capability,
                        ),
                    )
                }
            }
        } else if (Capabilities.canViewInApp(capability) && cachedPath != null && java.io.File(cachedPath).isFile) {
            controller.openViewer(
                ViewerTarget(
                    fileId = fileId,
                    name = name,
                    rootId = rootId,
                    relPath = relPath,
                    capability = capability,
                    size = size,
                    rev = rev,
                ),
            )
        } else {
            controller.setNotice(
                "Open it from the file list",
                "This document opens best from its own folder, where its viewer and share options live.",
                Tone.INFO,
            )
        }
    }

    val pcOnlyRecents = pcRecents.filter { pc -> recents.none { it.fileId == pc.fileId } }
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        if (recents.isNotEmpty()) {
            WorkspaceStripLabel("Continue")
            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(recents, key = { it.fileId }) { entry ->
                    WorkspaceRecentCard(
                        fileId = entry.fileId,
                        name = entry.name,
                        rev = entry.rev,
                        repo = repo,
                        state = recentStates[entry.fileId],
                        semantics = recentRowDescription(
                            entry,
                            entry.relPath.substringBeforeLast('/', "").ifBlank { null },
                            recentStates[entry.fileId],
                        ),
                        onClick = {
                            openInWorkspace(entry.fileId, entry.rootId, entry.relPath, entry.name, entry.size, entry.rev, entry.localPath)
                        },
                    )
                }
            }
        }
        if (pcOnlyRecents.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            WorkspaceStripLabel("From your PC")
            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(pcOnlyRecents, key = { it.fileId }) { file ->
                    WorkspaceRecentCard(
                        fileId = file.fileId,
                        name = file.name,
                        rev = file.rev,
                        repo = repo,
                        state = null,
                        semantics = "${file.name}, recently changed on your PC",
                        onClick = {
                            openInWorkspace(file.fileId, file.rootId, file.relPath, file.name, file.size, file.rev, null)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceStripLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = DocColors.Faint,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun WorkspaceRecentCard(
    fileId: String,
    name: String,
    rev: Long,
    repo: com.docworkspace.app.data.Repository,
    state: DocState?,
    semantics: String,
    onClick: () -> Unit,
) {
    val capability = Capabilities.forName(name)
    val thumb = rememberImageThumb(
        fileId = fileId,
        rev = rev,
        isImage = capability == "image",
        missing = false,
        repo = repo,
        edge = 384,
    )
    val face = fileTypeFace(name, capability, isDir = false)
    val dark = (0.2126f * DocColors.Background.red + 0.7152f * DocColors.Background.green + 0.0722f * DocColors.Background.blue) < 0.35f
    // A document's face is its content, not a glyph that could be any file.
    // The PC extracts text while indexing; showing the first lines here is
    // what makes a strip of cards a strip of documents. A-98 step 3.
    val snippet = if (thumb == null) rememberContentSnippet(fileId, rev, name, capability, repo) else null
    Column(
        Modifier
            .width(118.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics { contentDescription = semantics }
            .pressable(label = "Open $name", onClick = onClick)
            .padding(bottom = 4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (thumb != null) DocColors.Subtle
                    else androidx.compose.ui.graphics.Color(if (dark) face.darkBg else face.lightBg),
                )
                .border(
                    width = 1.dp,
                    color = DocColors.Ink.copy(alpha = if (dark) 0.10f else 0.07f),
                    shape = RoundedCornerShape(10.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else if (!snippet.isNullOrBlank()) {
                ContentSnippetFace(snippet, face, dark, maxLines = 4)
            } else {
                DocIcon(
                    kind = fileIcon(capability),
                    tint = androidx.compose.ui.graphics.Color(if (dark) face.darkFg else face.lightFg),
                    size = 40.dp,
                    strokeWidth = 1.35f,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            breakingName(name),
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Foreground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (state != null &&
            state != DocState.CACHED &&
            state != DocState.OFFLINE_PREPARED &&
            state != DocState.RECONCILED_WITH_HOST
        ) {
            Spacer(Modifier.height(3.dp))
            StatusPill(state)
        }
    }
}
/**
 * Attention is event-driven, not a permanent destination: when something
 * genuinely needs the person — a conflict to decide, a failure to retry,
 * work still waiting — it appears here at the workspace surface. When
 * nothing needs them, nothing claims their attention. A-98.
 */
@Composable
fun WorkspaceAttention(controller: AppController) {
    val conflicts = controller.conflictCount
    val failures = controller.syncIssues.filter {
        com.docworkspace.app.core.HomeAttentionPolicy.isIndependentFailure(it.state, it.detail)
    }
    val pending = controller.pendingCount
    if (conflicts == 0 && failures.isEmpty() && pending == 0) return

    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
        if (conflicts > 0) {
            WorkspaceAttentionRow(
                tone = DocColors.Danger,
                title = if (conflicts == 1) "1 change needs a decision" else "$conflicts changes need decisions",
                body = "Both versions are kept. Choose which continues.",
                action = "Review",
                onClick = { controller.selectTab(Tab.CONFLICTS) },
            )
        }
        if (failures.isNotEmpty()) {
            WorkspaceAttentionRow(
                tone = DocColors.Warning,
                title = if (failures.size == 1) "1 change did not reach the PC" else "${failures.size} changes did not reach the PC",
                body = "Nothing is lost — the work is safe on this phone.",
                action = if (controller.syncing) null else "Retry",
                onClick = { if (!controller.syncing) controller.retrySync() },
            )
        }
        if (pending > 0 && failures.isEmpty() && conflicts == 0) {
            WorkspaceAttentionRow(
                tone = DocColors.Muted,
                title = if (pending == 1) "1 edit waiting for the PC" else "$pending edits waiting for the PC",
                body = "They send themselves when the PC is reachable.",
                action = null,
                onClick = {},
            )
        }
    }
}

@Composable
private fun WorkspaceAttentionRow(
    tone: androidx.compose.ui.graphics.Color,
    title: String,
    body: String,
    action: String?,
    onClick: () -> Unit,
) {
    androidx.compose.foundation.layout.Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(DocColors.Elevated)
            .then(if (action != null) Modifier.pressable(label = action, onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(4.dp)
                .height(28.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(tone),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = DocColors.Foreground)
            Text(body, style = MaterialTheme.typography.labelSmall, color = DocColors.Muted)
        }
        if (action != null) {
            Text(action, style = MaterialTheme.typography.labelLarge, color = tone)
        }
    }
}

/**
 * The first lines of the document itself, set small on the family tile and
 * dissolving at the foot rather than cutting mid-line. Shared by every
 * surface that presents a document as a face: the workspace strips and the
 * browsing grid. A-98 step 3.
 */
@Composable
internal fun ContentSnippetFace(
    snippet: String,
    face: com.docworkspace.app.ui.FileTypeFace,
    dark: Boolean,
    maxLines: Int = 6,
) {
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp))) {
        Text(
            snippet
                .trim()
                .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
                .replace(Regex("(?m)^\\s*[-*+]\\s+"), "· ")
                .replace(Regex("\\n{2,}"), "\n"),
            modifier = Modifier.padding(8.dp),
            color = androidx.compose.ui.graphics.Color(if (dark) face.darkFg else face.lightFg).copy(alpha = 0.92f),
            style = MaterialTheme.typography.labelSmall.copy(
                lineHeight = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp),
            ),
            maxLines = maxLines,
            overflow = TextOverflow.Clip,
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(22.dp)
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(
                            androidx.compose.ui.graphics.Color(if (dark) face.darkBg else face.lightBg).copy(alpha = 0f),
                            androidx.compose.ui.graphics.Color(if (dark) face.darkBg else face.lightBg),
                        ),
                    ),
                ),
        )
    }
}

/** The content for a document's face, or null when it cannot honestly be
 * shown (binaries, missing extraction, offline without a copy). */
@Composable
internal fun rememberContentSnippet(
    fileId: String,
    rev: Long,
    name: String,
    capability: String,
    repo: com.docworkspace.app.data.Repository,
): String? {
    if (!Capabilities.canPreviewVersion(capability, name)) return null
    return androidx.compose.runtime.produceState<String?>(initialValue = null, fileId, rev) {
        value = repo.textPreview(fileId).getOrNull()?.text?.take(600)
    }.value
}
