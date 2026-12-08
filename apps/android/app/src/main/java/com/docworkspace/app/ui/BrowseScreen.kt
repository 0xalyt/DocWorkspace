package com.docworkspace.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.docworkspace.app.core.Capabilities
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.MirrorEntity
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.sync.MirrorEngine
import com.docworkspace.app.data.Repository
import com.docworkspace.app.net.EntryDto
import com.docworkspace.app.net.FailureKind
import com.docworkspace.app.net.HostFailure
import com.docworkspace.app.net.RootDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The daily screen. It always separates two things: what the PC is offering
 * right now, and what this phone can already open without the PC. A failed
 * request therefore never looks like an empty workspace.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(controller: AppController, repo: Repository) {
    val scope = rememberCoroutineScope()
    var roots by remember { mutableStateOf<List<RootDto>>(emptyList()) }
    // Seeded from the controller, so a rotation or a tab change returns to the
    // same folder instead of the top of the workspace.
    var rootId by remember { mutableStateOf(controller.browseRootId) }
    var path by remember {
        mutableStateOf(controller.browsePath.split('/').filter { it.isNotBlank() })
    }
    var entries by remember { mutableStateOf<List<EntryDto>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<HostFailure?>(null) }
    var states by remember { mutableStateOf<Map<String, DocState>>(emptyMap()) }
    var offline by remember { mutableStateOf<List<CacheEntry>>(emptyList()) }
    var progress by remember { mutableStateOf<Map<String, Float>>(emptyMap()) }
    // At most 50 progress updates per download, instead of one per 64 KiB chunk.
    val progressReported = remember { java.util.concurrent.ConcurrentHashMap<String, Float>() }
    var pendingKeep by remember { mutableStateOf<EntryDto?>(null) }
    var detail by remember { mutableStateOf<EntryDto?>(null) }
    var detailCached by remember { mutableStateOf<CacheEntry?>(null) }
    var detailState by remember { mutableStateOf<DocState?>(null) }
    var query by remember { mutableStateOf("") }
    // All | text | pdf | image | word | offline. Never hides a type: ``All``
    // still lists unknown formats with an honest label.
    var typeFilter by remember { mutableStateOf("all") }
    var sort by remember { mutableStateOf("name") }
    // New files/folders exist as durable outbox rows before the PC sees them.
    var pendingCreates by remember { mutableStateOf<List<OutboxEntity>>(emptyList()) }
    var showCreate by remember { mutableStateOf(false) }
    // Keeping the whole share on the phone: one durable job, shown as a strip
    // under the header so progress is visible without opening anything.
    var showShareSync by remember { mutableStateOf(false) }
    var shareJob by remember { mutableStateOf<MirrorEntity?>(null) }
    var sharePlan by remember { mutableStateOf<MirrorEngine.Plan?>(null) }
    var sharePlanning by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val layout = DocLayout.current
    val wide = layout.supportsTwoPane

    LaunchedEffect(rootId, path) {
        controller.rememberBrowseLocation(rootId, path.joinToString("/"))
    }

    suspend fun loadShareJob() {
        val id = rootId
        shareJob = withContext(Dispatchers.IO) { id?.let { repo.mirrorJob(it) } }
    }

    LaunchedEffect(rootId, controller.lastSyncedAt) {
        loadShareJob()
    }

    // A running pass rewrites its own row as each file lands. This poll only
    // reads, so watching progress never competes with the transfer.
    LaunchedEffect(shareJob?.state, rootId) {
        while (shareJob?.state == MirrorEngine.STATE_RUNNING) {
            kotlinx.coroutines.delay(700)
            loadShareJob()
        }
    }

    suspend fun loadStates(list: List<EntryDto>) {
        val map = withContext(Dispatchers.IO) {
            repo.statesFor(list.filter { !it.isDir }.mapNotNull { it.fileId })
        }
        states = states + map
    }

    suspend fun loadOffline() {
        offline = withContext(Dispatchers.IO) {
            repo.pinnedEntries().sortedBy { it.name.lowercase() }
        }
    }

    suspend fun loadPendingCreates() {
        pendingCreates = withContext(Dispatchers.IO) { repo.pendingCreates() }
    }

    fun loadDir(id: String, dir: String) {
        loading = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.tree(id, dir) }
            loading = false
            result.onSuccess {
                entries = it
                loadStates(it)
            }.onFailure {
                error = HostFailure.from(it)
                entries = emptyList()
            }
        }
    }

    fun loadAll() {
        loading = true
        error = null
        scope.launch {
            loadOffline()
            val result = withContext(Dispatchers.IO) { repo.roots() }
            result.onSuccess { list ->
                roots = list
                val current = list.firstOrNull { it.rootId == rootId } ?: list.firstOrNull()
                if (current == null) {
                    rootId = null
                    entries = emptyList()
                    loading = false
                } else {
                    rootId = current.rootId
                    loading = false
                    loadDir(current.rootId, path.joinToString("/"))
                }
            }.onFailure {
                error = HostFailure.from(it)
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) {
        loadAll()
        loadPendingCreates()
    }

    // A completed sync can bring new PC revisions, so refresh quietly.
    LaunchedEffect(controller.lastSyncedAt) {
        if (controller.lastSyncedAt != null) {
            val id = rootId
            if (id != null) loadDir(id, path.joinToString("/"))
            loadOffline()
            loadPendingCreates()
        }
    }

    fun openDetails(entry: EntryDto) {
        detail = entry
        detailCached = null
        detailState = null
        val fileId = entry.fileId ?: return
        scope.launch {
            val cached = withContext(Dispatchers.IO) { repo.cached(fileId) }
            val state = withContext(Dispatchers.IO) { repo.stateFor(fileId) }
            if (detail?.fileId == fileId) {
                detailCached = cached
                detailState = state
            }
        }
    }

    fun keepOffline(entry: EntryDto) {
        val fileId = entry.fileId ?: return
        progressReported.remove(fileId)
        progress = progress + (fileId to 0f)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.download(
                    fileId = fileId,
                    rootId = rootId ?: "",
                    relPath = entry.relPath,
                    name = entry.name,
                    expectedSize = entry.size,
                    pin = true,
                    onProgress = { fraction ->
                        val last = progressReported[fileId] ?: -1f
                        if (fraction - last >= 0.02f || fraction >= 1f) {
                            progressReported[fileId] = fraction
                            scope.launch { progress = progress + (fileId to fraction) }
                        }
                    },
                )
            }
            progressReported.remove(fileId)
            progress = progress - fileId
            pendingKeep = null
            if (result.success) {
                loadDir(rootId ?: "", path.joinToString("/"))
                loadOffline()
                controller.setNotice(
                    "Kept on this phone",
                    "${entry.name} is downloaded and verified. It stays available without the PC and is protected from cleanup.",
                    Tone.SUCCESS,
                )
            } else {
                controller.setNotice("Not downloaded", result.message ?: "Try again", Tone.DANGER)
            }
        }
    }

    suspend fun ensureLocal(entry: EntryDto, ownerRootId: String): CacheEntry? {
        val fileId = entry.fileId ?: return null
        val cached = withContext(Dispatchers.IO) { repo.cached(fileId) }
        if (cached != null && java.io.File(cached.localPath).isFile) return cached
        progressReported.remove(fileId)
        progress = progress + (fileId to 0f)
        val result = withContext(Dispatchers.IO) {
            repo.download(
                fileId = fileId,
                rootId = ownerRootId,
                relPath = entry.relPath,
                name = entry.name,
                expectedSize = entry.size,
                pin = false,
                onProgress = { fraction ->
                    val last = progressReported[fileId] ?: -1f
                    if (fraction - last >= 0.02f || fraction >= 1f) {
                        progressReported[fileId] = fraction
                        scope.launch { progress = progress + (fileId to fraction) }
                    }
                },
            )
        }
        progressReported.remove(fileId)
        progress = progress - fileId
        if (!result.success) {
            controller.setNotice(
                "Could not open",
                result.message ?: "The document could not be downloaded.",
                Tone.DANGER,
            )
            return null
        }
        return withContext(Dispatchers.IO) { repo.cached(fileId) }
    }

    /**
     * Non-text formats are never pushed through the text editor. The verified
     * local copy is handed to the system's own viewer through FileProvider, so
     * a PDF stays a PDF and an image stays an image.
     */
    fun openExternally(entry: EntryDto, ownerRootId: String) {
        val capability = Capabilities.resolve(entry.capability, entry.name)
        scope.launch {
            val cached = ensureLocal(entry, ownerRootId) ?: return@launch
            val file = java.io.File(cached.localPath)
            try {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
                val intent = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, Capabilities.externalMime(capability, entry.mime, entry.name))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                controller.setNotice(
                    "No app can open this file",
                    "${entry.name} is downloaded and verified on this phone, but no installed app handles ${Capabilities.label(capability)}. Install a viewer, or keep it for offline use.",
                    Tone.WARNING,
                )
            } catch (_: Exception) {
                controller.setNotice(
                    "Could not hand this file over",
                    "The copy on this phone is intact. Try again, or keep it for offline use.",
                    Tone.DANGER,
                )
            }
        }
    }

    fun open(entry: EntryDto, ownerRootId: String = rootId ?: "") {
        if (entry.missing) {
            controller.setNotice(
                "Missing on the PC",
                "${entry.name} was deleted or moved outside DocWorkspace. Restore it from the PC app's version history, then refresh here.",
                Tone.DANGER,
            )
            return
        }
        val capability = Capabilities.resolve(entry.capability, entry.name)
        if (!entry.isText || !Capabilities.canEditInApp(capability, entry.size)) {
            if (entry.isText) {
                controller.setNotice(
                    "Too large to edit here",
                    "${entry.name} is ${StoragePolicy.formatBytes(entry.size)}. DocWorkspace opens text comfortably up to ${StoragePolicy.formatBytes(Capabilities.MAX_EDITABLE_BYTES)}; beyond that it would make typing unreliable. The file stays available and can be opened in another app.",
                    Tone.INFO,
                )
                openExternally(entry, ownerRootId)
                return
            }
            openExternally(entry, ownerRootId)
            return
        }
        scope.launch {
            val cached = ensureLocal(entry, ownerRootId) ?: return@launch
            controller.openEditor(
                EditTarget(
                    fileId = cached.fileId,
                    name = entry.name,
                    rootId = ownerRootId,
                    relPath = entry.relPath,
                    editable = entry.editable,
                    capability = capability,
                ),
            )
        }
    }

    fun openCached(entry: CacheEntry) {
        controller.openEditor(
            EditTarget(
                fileId = entry.fileId,
                name = entry.name,
                rootId = entry.rootId,
                relPath = entry.relPath,
                editable = true,
                capability = Capabilities.forName(entry.name),
            ),
        )
    }

    /** A file approved on its own opens without exposing the rest of its folder. */
    fun openSharedRoot(root: RootDto) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.tree(root.rootId, "") }
            result.onSuccess { list ->
                val entry = list.firstOrNull()
                if (entry == null) {
                    controller.setNotice(
                        "This file is unavailable",
                        "${root.name} is approved, but the PC does not have it right now. Nothing was changed.",
                        Tone.WARNING,
                    )
                } else {
                    open(entry, root.rootId)
                }
            }.onFailure { error ->
                val failure = HostFailure.from(error)
                controller.setNotice(failure.title, failure.detail, Tone.DANGER)
            }
        }
    }

    val currentRoot = roots.firstOrNull { it.rootId == rootId }
    val sharedRoots = roots.filter {
        it.isFile && !it.paused && !it.missing && it.rootId != rootId
    }
    val needle = query.trim().lowercase()
    fun formatOf(entry: EntryDto) = Capabilities.resolve(entry.capability, entry.name)
    fun matchesType(entry: EntryDto): Boolean = when (typeFilter) {
        "text" -> formatOf(entry) in EntryDto.TEXT_CAPABILITIES
        "pdf" -> formatOf(entry) == "pdf"
        "image" -> formatOf(entry) == "image"
        "word" -> formatOf(entry) == "word"
        "offline" -> entry.fileId?.let { states[it] } == DocState.OFFLINE_PREPARED
        else -> true
    }
    fun rootMatchesType(root: RootDto): Boolean = when (typeFilter) {
        "text" -> Capabilities.forName(root.name) in EntryDto.TEXT_CAPABILITIES
        "pdf" -> Capabilities.forName(root.name) == "pdf"
        "image" -> Capabilities.forName(root.name) == "image"
        "word" -> Capabilities.forName(root.name) == "word"
        "offline" -> false
        else -> true
    }
    val sharedShown = if (path.isEmpty()) {
        sharedRoots.filter {
            (needle.isEmpty() || it.name.lowercase().contains(needle)) && rootMatchesType(it)
        }
    } else {
        emptyList()
    }
    // Recompute only when the folder, search, type or order changes; a progress
    // tick or a state refresh must not re-sort 1,000 rows on every frame.
    val visibleEntries = remember(entries, query, typeFilter, sort) {
        entries
            .filter { needle.isEmpty() || it.name.lowercase().contains(needle) }
            .filter { it.isDir || matchesType(it) }
            .sortedWith(
                when (sort) {
                    "recent" -> compareBy<EntryDto> { !it.isDir }.thenByDescending { it.mtime }
                        .thenBy { it.name.lowercase() }
                    "size" -> compareBy<EntryDto> { !it.isDir }.thenByDescending { it.size }
                        .thenBy { it.name.lowercase() }
                    else -> compareBy<EntryDto> { !it.isDir }.thenBy { it.name.lowercase() }
                },
            )
    }

    fun removeOffline(entry: EntryDto) {
        val id = entry.fileId ?: return
        scope.launch {
            withContext(Dispatchers.IO) { repo.unpin(id) }
            detail = null
            rootId?.let { loadDir(it, path.joinToString("/")) }
            loadOffline()
            controller.setNotice(
                "Protection removed",
                "${entry.name} can now be cleaned up when space is needed.",
                Tone.INFO,
            )
        }
    }

    val hostname = controller.host?.name ?: "your PC"
    val connected = controller.connected

    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
        ScreenHeader(
            title = if (path.isEmpty()) {
                roots.firstOrNull { it.rootId == rootId }?.name ?: "Browse"
            } else {
                path.last()
            },
            subtitle = when {
                controller.syncing -> "Syncing with $hostname…"
                connected -> "From $hostname · live"
                else -> "Last known listing from $hostname"
            },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconAction(
                        icon = DocIconKind.Cloud,
                        label = "Keep this share on the phone",
                        enabled = currentRoot != null && !sharePlanning,
                        onClick = {
                            val owner = currentRoot
                            if (owner != null) {
                                showShareSync = true
                                if (shareJob == null) {
                                    sharePlanning = true
                                    sharePlan = null
                                    scope.launch {
                                        val dir = path.joinToString("/")
                                        val result = withContext(Dispatchers.IO) {
                                            repo.planShare(owner.rootId, dir)
                                        }
                                        sharePlanning = false
                                        result.onSuccess { sharePlan = it }.onFailure {
                                            controller.setNotice(
                                                "Could not read this share",
                                                "Your PC did not answer. Nothing was downloaded.",
                                                Tone.WARNING,
                                            )
                                        }
                                        loadShareJob()
                                    }
                                }
                            }
                        },
                    )
                    IconAction(
                        icon = DocIconKind.Plus,
                        label = "Create a file or folder on the PC",
                        // A share can be a single file. The PC refuses every create
                        // there and the phone used to queue the op anyway, so the
                        // sheet promised something the host would always reject.
                        enabled = currentRoot?.canEdit == true && currentRoot?.isFile != true,
                        onClick = { showCreate = true },
                    )
                    IconAction(
                        icon = DocIconKind.Sync,
                        label = "Sync now",
                        enabled = !controller.syncing,
                        onClick = { controller.syncNow() },
                    )
                }
            },
        )

        val keeping = shareJob
        if (keeping != null && keeping.state != MirrorEngine.STATE_CANCELLED) {
            MirrorStrip(job = keeping, onOpen = { showShareSync = true })
        }

        if (currentRoot?.isFile == true && path.isEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Shared as a single file, so there is nowhere to create. To add, rename or delete, share a folder from your PC.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
            }
        }

        if (currentRoot?.accessMode == "VIEW" && path.isEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "View only — the PC will refuse edits to this resource.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Warning,
                )
            }
        }

        BrowseToolbar(
            query = query,
            onQuery = { query = it },
            filter = typeFilter,
            onFilter = { typeFilter = it },
            sort = sort,
            onSort = { sort = it },
        )

        if (roots.size > 1 && path.isEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(roots, key = { it.rootId }) { root ->
                    Chip(
                        text = root.name,
                        active = root.rootId == rootId,
                        icon = if (root.isFile) DocIconKind.Document else DocIconKind.Folder,
                        onClick = {
                            if (root.rootId != rootId) {
                                rootId = root.rootId
                                path = emptyList()
                                loadDir(root.rootId, "")
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (path.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(
                    icon = DocIconKind.Back,
                    label = "Back to the parent folder",
                    onClick = {
                        val parent = path.dropLast(1)
                        path = parent
                        rootId?.let { loadDir(it, parent.joinToString("/")) }
                    },
                )
                LazyRow(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item {
                        Text(
                            roots.firstOrNull { it.rootId == rootId }?.name ?: "Home",
                            style = MaterialTheme.typography.labelMedium,
                            color = DocColors.Faint,
                        )
                    }
                    items(path) { segment ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "/",
                                style = MaterialTheme.typography.labelMedium,
                                color = DocColors.Faint,
                                modifier = Modifier.padding(horizontal = 3.dp),
                            )
                            Text(
                                segment,
                                style = MaterialTheme.typography.labelMedium,
                                color = DocColors.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        val failure = error
        when {
            failure != null -> DisconnectedContent(
                failure = failure,
                offline = offline,
                onRetry = { loadAll() },
                onOpenCached = ::openCached,
                onSettings = { controller.selectTab(Tab.SETTINGS) },
            )

            loading -> SkeletonRows(rows = 5)

            roots.isEmpty() -> EmptyState(
                icon = DocIconKind.Folder,
                title = "Nothing shared yet",
                body = "On your PC, open DocWorkspace → Files and choose a folder to share. It will appear here.",
                actionLabel = "Check again",
                onAction = { loadAll() },
            )

            visibleEntries.isEmpty() && sharedShown.isEmpty() && pendingCreates.isEmpty() -> EmptyState(
                icon = DocIconKind.Folder,
                title = if (query.isNotBlank() || typeFilter != "all") "Nothing matches" else "This folder is empty",
                body = if (query.isNotBlank() || typeFilter != "all") {
                    "Clear the search or choose All to see everything the PC approved. Nothing was removed."
                } else {
                    "Documents added on the PC appear here after its next scan. Every approved format is listed, including ones this app cannot edit."
                },
                actionLabel = if (query.isNotBlank() || typeFilter != "all") "Clear filters" else "Refresh",
                onAction = {
                    if (query.isNotBlank() || typeFilter != "all") {
                        query = ""
                        typeFilter = "all"
                    } else {
                        loadAll()
                    }
                },
            )

            else -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                if (pendingCreates.isNotEmpty()) {
                    item(key = "pending-header") {
                        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp)) {
                            SectionLabel("Being created")
                            Text(
                                "Saved on this phone first. Each row becomes a real file on the PC once it confirms; none is claimed as created early.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Faint,
                                modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
                            )
                        }
                    }
                    items(pendingCreates, key = { "pending-${it.opId}" }) { op ->
                        PendingCreateRow(
                            op = op,
                            destination = listOfNotNull(
                                currentRoot?.name,
                                op.dirPath.ifBlank { null },
                                op.fileName,
                            ).joinToString(" / "),
                            onRetry = { controller.retrySync() },
                            onDiscard = {
                                scope.launch {
                                    val removed = withContext(Dispatchers.IO) { repo.discardCreate(op.opId) }
                                    if (removed) loadPendingCreates()
                                }
                            },
                        )
                        DividerLine(insetStart = 60)
                    }
                }
                if (sharedShown.isNotEmpty()) {
                    item(key = "shared-header") {
                        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp)) {
                            SectionLabel("Shared files")
                            Text(
                                "Approved one by one. Their folders and sibling files stay private.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Faint,
                                modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
                            )
                        }
                    }
                    items(sharedShown, key = { "shared-${it.rootId}" }) { root ->
                        SharedFileRow(
                            root = root,
                            onClick = { openSharedRoot(root) },
                        )
                        DividerLine(insetStart = 60)
                    }
                }
                item(key = "count") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            buildString {
                                val folders = visibleEntries.count { it.isDir }
                                val files = visibleEntries.size - folders
                                if (folders > 0) append("$folders folder${if (folders == 1) "" else "s"}")
                                if (folders > 0 && files > 0) append(" · ")
                                if (files > 0) append("$files document${if (files == 1) "" else "s"}")
                                if (sharedShown.isNotEmpty()) append(" · ${sharedShown.size} shared individually")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = DocColors.Faint,
                        )
                    }
                }
                items(visibleEntries, key = { it.relPath + it.name }) { entry ->
                    val fileId = entry.fileId
                    val state = fileId?.let { states[it] }
                    val fraction = fileId?.let { progress[it] }
                    BrowseRow(
                        entry = entry,
                        state = state,
                        fraction = fraction,
                        onClick = {
                            if (entry.isDir) {
                                path = path + entry.name
                                rootId?.let { loadDir(it, path.joinToString("/")) }
                            } else {
                                open(entry)
                            }
                        },
                        onKeep = { pendingKeep = entry },
                        onDetails = { openDetails(entry) },
                    )
                    DividerLine(insetStart = 60)
                }
                item(key = "footer") { Spacer(Modifier.height(12.dp)) }
            }
        }
        }

        if (wide) {
            Box(Modifier.width(1.dp).fillMaxHeight().background(DocColors.Border))
            DetailsPane(
                entry = detail,
                cached = detailCached,
                state = detailState,
                onClose = { detail = null },
                onOpen = {
                    detail = null
                    open(it)
                },
                onKeep = { pendingKeep = it },
                onRemoveOffline = { removeOffline(it) },
            )
        }
    }

    if (showShareSync) {
        ShareSyncSheet(
            rootName = currentRoot?.name ?: "this share",
            dirPath = path.joinToString(" / "),
            job = shareJob,
            plan = sharePlan,
            planning = sharePlanning,
            onDismiss = { showShareSync = false },
            onStart = { mode ->
                val owner = currentRoot
                showShareSync = false
                if (owner != null) {
                    val id = owner.rootId
                    val dir = path.joinToString("/")
                    sharePlan = null
                    scope.launch {
                        var report: MirrorEngine.Report? = null
                        val work = launch {
                            report = withContext(Dispatchers.IO) {
                                repo.syncShare(id, owner.name, dir, mode)
                            }
                        }
                        // Keep the strip moving while the pass writes files.
                        while (work.isActive) {
                            loadShareJob()
                            kotlinx.coroutines.delay(600)
                        }
                        work.join()
                        loadShareJob()
                        loadOffline()
                        val result = report
                        controller.setNotice(
                            when {
                                result == null -> "Share not copied"
                                result.state == MirrorEngine.STATE_PAUSED -> "Paused, nothing lost"
                                result.failed > 0 -> "Copied, with a few gaps"
                                mode == MirrorEngine.MODE_KEEP -> "This share stays in step"
                                else -> "This share is on your phone"
                            },
                            result?.message ?: "Your PC did not answer. Nothing was downloaded.",
                            if (result == null || result.failed > 0 || result.state == MirrorEngine.STATE_PAUSED) {
                                Tone.WARNING
                            } else {
                                Tone.SUCCESS
                            },
                        )
                    }
                }
            },
            onPause = {
                val id = rootId
                if (id != null) {
                    scope.launch {
                        withContext(Dispatchers.IO) { repo.pauseShare(id) }
                        loadShareJob()
                    }
                }
            },
            onResume = {
                val id = rootId
                if (id != null) {
                    val owner = currentRoot
                    val dir = path.joinToString("/")
                    sharePlan = null
                    scope.launch {
                        val work = launch {
                            withContext(Dispatchers.IO) {
                                val existing = repo.mirrorJob(id)
                                if (existing == null || existing.state == MirrorEngine.STATE_CANCELLED) {
                                    repo.syncShare(id, owner?.name ?: "share", dir, MirrorEngine.MODE_ONCE)
                                } else {
                                    repo.resumeShare(id)
                                }
                            }
                        }
                        while (work.isActive) {
                            loadShareJob()
                            kotlinx.coroutines.delay(600)
                        }
                        work.join()
                        loadShareJob()
                        loadOffline()
                    }
                }
            },
            onStop = {
                val id = rootId
                if (id != null) {
                    scope.launch {
                        withContext(Dispatchers.IO) { repo.cancelShare(id) }
                        loadShareJob()
                    }
                }
            },
            onForget = {
                val id = rootId
                if (id != null) {
                    scope.launch {
                        withContext(Dispatchers.IO) { repo.forgetShare(id) }
                        shareJob = null
                        sharePlan = null
                    }
                }
            },
        )
    }

    if (showCreate && currentRoot?.isFile != true) {
        val owner = currentRoot
        CreateSheet(
            rootName = owner?.name ?: "your PC",
            folderPath = path.joinToString(" / "),
            onDismiss = { showCreate = false },
            onCreate = { isFolder, fullName, content ->
                val ownerId = rootId
                if (ownerId == null) {
                    controller.setNotice(
                        "Nothing to create in",
                        "Choose a shared folder first.",
                        Tone.WARNING,
                    )
                } else {
                    showCreate = false
                    val dir = path.joinToString("/")
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            if (isFolder) {
                                repo.queueCreateFolder(ownerId, dir, fullName)
                            } else {
                                repo.queueCreateFile(ownerId, dir, fullName, content)
                            }
                        }
                        loadPendingCreates()
                        controller.setNotice(
                            if (isFolder) "Folder saved on this phone" else "File saved on this phone",
                            "\"$fullName\" is queued for ${owner?.name ?: "your PC"}" +
                                (if (dir.isBlank()) "" else " / ${path.joinToString(" / ")}") +
                                ". Nothing is claimed as created until the PC confirms; retries keep the same operation.",
                            Tone.INFO,
                        )
                        controller.syncNow(announce = false)
                    }
                }
            },
        )
    }

    val prep = pendingKeep
    if (prep != null) {
        ConfirmDialog(
            title = "Keep for offline?",
            body = buildString {
                append(prep.name)
                append(" · ")
                append(StoragePolicy.formatBytes(prep.size))
                append(
                    "\n\nIt downloads in full, is checked against the PC's copy, and stays on this phone " +
                        "until you remove protection. Cleanup never removes it.",
                )
            },
            confirmLabel = "Keep offline",
            onConfirm = { keepOffline(prep) },
            onDismiss = { pendingKeep = null },
        )
    }

    val shown = detail
    if (shown != null && !wide) {
        val cached = detailCached
        val pinned = cached?.pinned == true
        ModalBottomSheet(
            onDismissRequest = { detail = null },
            containerColor = DocColors.Elevated,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 30.dp),
            ) {
                Text(
                    shown.name,
                    style = MaterialTheme.typography.headlineSmall,
                    color = DocColors.Foreground,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    shown.relPath.ifBlank { shown.name },
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    detailState?.let { StatusPill(it) }
                    if (pinned) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Protected from cleanup",
                            style = MaterialTheme.typography.labelSmall,
                            color = DocColors.Success,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                KeyValueRow("Size", StoragePolicy.formatBytes(shown.size))
                KeyValueRow(
                    "On the PC",
                    if (shown.rev > 0) "Revision ${shown.rev}" else "Not indexed yet",
                )
                KeyValueRow(
                    "On this phone",
                    when {
                        cached == null -> "Not downloaded"
                        pinned -> "Available offline"
                        else -> "Cached copy"
                    },
                )
                val format = Capabilities.resolve(shown.capability, shown.name)
                KeyValueRow("Format", "${Capabilities.label(format)} · ${Capabilities.actionLabel(format)}")
                KeyValueRow("Access", if (shown.editable) "View and edit" else "View only")
                Spacer(Modifier.height(18.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PrimaryButton("Open", Modifier.weight(1f)) {
                        detail = null
                        open(shown)
                    }
                    if (pinned) {
                        QuietButton("Remove offline copy") {
                            val id = shown.fileId ?: return@QuietButton
                            detail = null
                            scope.launch {
                                withContext(Dispatchers.IO) { repo.unpin(id) }
                                loadDir(rootId ?: "", path.joinToString("/"))
                                loadOffline()
                                controller.setNotice(
                                    "Protection removed",
                                    "${shown.name} can now be cleaned up when space is needed.",
                                    Tone.INFO,
                                )
                            }
                        }
                    } else if (shown.fileId != null) {
                        QuietButton("Keep offline") {
                            detail = null
                            pendingKeep = shown
                        }
                    }
                }
            }
        }
    }
}

/**
 * Width inspector for tablets and foldables: the details that open in a modal
 * sheet on a phone live beside the list once there is room, so browsing keeps
 * its place and the folder stays visible while you decide.
 */
@Composable
private fun DetailsPane(
    entry: EntryDto?,
    cached: CacheEntry?,
    state: DocState?,
    onClose: () -> Unit,
    onOpen: (EntryDto) -> Unit,
    onKeep: (EntryDto) -> Unit,
    onRemoveOffline: (EntryDto) -> Unit,
) {
    Column(
        Modifier
            .width(348.dp)
            .fillMaxHeight()
            .background(DocColors.Background)
            .verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Details",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Faint,
                modifier = Modifier.weight(1f),
            )
            IconAction(
                icon = DocIconKind.Close,
                label = "Close details",
                onClick = onClose,
            )
        }

        if (entry == null) {
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(DocColors.Subtle),
                contentAlignment = Alignment.Center,
            ) {
                DocIcon(DocIconKind.More, DocColors.Faint, size = 18.dp)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Nothing selected",
                style = MaterialTheme.typography.titleMedium,
                color = DocColors.Foreground,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                "Choose \u22ef beside a document to see its revision, format and offline copy here while the list stays in view.",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
            )
            return@Column
        }

        val pinned = cached?.pinned == true
        Spacer(Modifier.height(6.dp))
        Text(
            entry.name,
            style = MaterialTheme.typography.headlineSmall,
            color = DocColors.Foreground,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            entry.relPath.ifBlank { entry.name },
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Muted,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            state?.let { StatusPill(it) }
            if (pinned) {
                Spacer(Modifier.width(6.dp))
                Text(
                    "Protected",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Success,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        KeyValueRow("Size", StoragePolicy.formatBytes(entry.size))
        KeyValueRow("On the PC", if (entry.rev > 0) "Revision ${entry.rev}" else "Not indexed yet")
        KeyValueRow(
            "On this phone",
            when {
                cached == null -> "Not downloaded"
                pinned -> "Available offline"
                else -> "Cached copy"
            },
        )
        val format = Capabilities.resolve(entry.capability, entry.name)
        KeyValueRow("Format", "${Capabilities.label(format)} · ${Capabilities.actionLabel(format)}")
        KeyValueRow("Access", if (entry.editable) "View and edit" else "View only")
        Spacer(Modifier.height(16.dp))
        PrimaryButton("Open", Modifier.fillMaxWidth()) { onOpen(entry) }
        Spacer(Modifier.height(4.dp))
        if (pinned) {
            QuietButton("Remove offline copy") { onRemoveOffline(entry) }
        } else if (entry.fileId != null) {
            QuietButton("Keep offline") { onKeep(entry) }
        }
    }
}

@Composable
private fun BrowseRow(
    entry: EntryDto,
    state: DocState?,
    fraction: Float?,
    onClick: () -> Unit,
    onKeep: () -> Unit,
    onDetails: () -> Unit,
) {
    val prepared = state == DocState.OFFLINE_PREPARED
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .pressable(
                label = if (entry.isDir) "Open folder ${entry.name}" else "Open ${entry.name}",
                onClick = onClick,
            )
            .padding(start = 10.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)
            .semantics { contentDescription = entry.name },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (entry.isDir) DocColors.Subtle else DocColors.AccentSoft),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(
                kind = if (entry.isDir) {
                    DocIconKind.Folder
                } else {
                    fileIcon(Capabilities.resolve(entry.capability, entry.name))
                },
                tint = if (entry.isDir) DocColors.Muted else DocColors.Accent,
                size = 18.dp,
            )
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                style = MaterialTheme.typography.titleMedium,
                color = if (entry.missing) DocColors.Muted else DocColors.Foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val format = Capabilities.resolve(entry.capability, entry.name)
                Text(
                    when {
                        entry.missing -> "Missing on the PC"
                        entry.isDir -> "Folder"
                        state == DocState.OFFLINE_PREPARED ->
                            "${Capabilities.label(format)} · ${StoragePolicy.formatBytes(entry.size)} · offline"
                        !entry.isText ->
                            "${Capabilities.label(format)} · ${Capabilities.actionLabel(format)} · ${StoragePolicy.formatBytes(entry.size)}"
                        entry.rev > 0 ->
                            "${StoragePolicy.formatBytes(entry.size)} · rev ${entry.rev}"
                        else -> StoragePolicy.formatBytes(entry.size)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (entry.missing) DocColors.Danger else DocColors.Faint,
                    maxLines = 1,
                )
                if (state != null && state != DocState.REMOTE && state != DocState.OFFLINE_PREPARED) {
                    Spacer(Modifier.width(8.dp))
                    StatusPill(state)
                }
            }
        }

        when {
            fraction != null -> Text(
                "${(fraction * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Accent,
                modifier = Modifier.padding(horizontal = 8.dp),
            )

            entry.isDir -> DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 16.dp)

            entry.missing -> Text(
                "Missing",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Danger,
                modifier = Modifier.padding(horizontal = 8.dp),
            )

            prepared -> Row(
                Modifier.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DocIcon(DocIconKind.Cloud, DocColors.Success, size = 15.dp)
                Spacer(Modifier.width(4.dp))
                Text("Offline", style = MaterialTheme.typography.labelSmall, color = DocColors.Success)
            }

            else -> Row(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(DocColors.AccentSoft)
                    .pressable(label = "Keep ${entry.name} for offline use", onClick = onKeep)
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                DocIcon(DocIconKind.Cloud, DocColors.Accent, size = 14.dp)
                Text(
                    "Offline",
                    style = MaterialTheme.typography.labelMedium,
                    color = DocColors.Accent,
                )
            }
        }
        if (!entry.isDir) {
            IconAction(
                icon = DocIconKind.More,
                label = "Details for ${entry.name}",
                tint = DocColors.Faint,
                onClick = onDetails,
            )
        }
    }
}

/**
 * Shown when the PC cannot be reached. It explains the cause in one sentence,
 * offers the one useful action, and keeps the offline documents reachable.
 */
@Composable
private fun DisconnectedContent(
    failure: HostFailure,
    offline: List<CacheEntry>,
    onRetry: () -> Unit,
    onOpenCached: (CacheEntry) -> Unit,
    onSettings: () -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        item(key = "error") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(DocColors.Elevated)
                    .padding(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (failure.needsPairing) DocColors.WarningSoft else DocColors.Subtle),
                        contentAlignment = Alignment.Center,
                    ) {
                        DocIcon(
                            if (failure.needsPairing) DocIconKind.Shield else DocIconKind.Cloud,
                            if (failure.needsPairing) DocColors.Warning else DocColors.Muted,
                            size = 17.dp,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        failure.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    failure.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    failure.action,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Foreground,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (failure.canRetry) {
                        PrimaryButton(
                            if (failure.kind == FailureKind.CONTRACT) "Check again" else "Try again",
                            onClick = onRetry,
                        )
                    }
                    if (failure.needsPairing) {
                        QuietButton("Connection settings", onClick = onSettings)
                    }
                }
                if (failure.kind == FailureKind.CONTRACT) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "This is a version mismatch, not a network problem. Install the same DocWorkspace build on both devices.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Faint,
                    )
                }
            }
        }

        if (offline.isNotEmpty()) {
            item(key = "offline-header") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Available without the PC",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Muted,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${offline.size} kept",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Faint,
                    )
                }
            }
            items(offline, key = { "offline-${it.fileId}" }) { entry ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .pressable(label = "Open ${entry.name} offline", onClick = { onOpenCached(entry) })
                        .padding(vertical = 10.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(DocColors.SuccessSoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        DocIcon(DocIconKind.Document, DocColors.Success, size = 18.dp)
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
                            "${StoragePolicy.formatBytes(entry.size)} · verified on this phone",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                        )
                    }
                    DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 16.dp)
                }
            }
        } else {
            item(key = "offline-empty") {
                Text(
                    "No documents are prepared for offline use yet. When the PC is reachable, tap Offline next to a document.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    modifier = Modifier.padding(top = 18.dp),
                )
            }
        }
    }
}

/** Search, format filter and sort, always visible above the listing. */
@Composable
private fun BrowseToolbar(
    query: String,
    onQuery: (String) -> Unit,
    filter: String,
    onFilter: (String) -> Unit,
    sort: String,
    onSort: (String) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SearchField(
            value = query,
            onValueChange = onQuery,
            placeholder = "Search by file name",
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            LazyRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val filters = listOf(
                    "all" to "All",
                    "text" to "Text",
                    "pdf" to "PDF",
                    "image" to "Images",
                    "word" to "Word",
                    "offline" to "Offline",
                )
                items(filters, key = { it.first }) { (id, label) ->
                    Chip(text = label, active = filter == id, onClick = { onFilter(id) })
                }
            }
            Spacer(Modifier.width(6.dp))
            listOf("name" to "Name", "recent" to "Recent", "size" to "Size").forEach { (id, label) ->
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (sort == id) DocColors.Foreground else DocColors.Faint,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .pressable(label = "Sort by $label", onClick = { onSort(id) })
                        .padding(horizontal = 7.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** One individually approved file, grouped under "Shared files". */
@Composable
private fun SharedFileRow(root: RootDto, onClick: () -> Unit) {
    val format = Capabilities.forName(root.name)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .pressable(label = "Open ${root.name}", onClick = onClick)
            .padding(start = 10.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)
            .semantics { contentDescription = root.name },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(DocColors.AccentSoft),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(DocIconKind.Document, DocColors.Accent, size = 18.dp)
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                root.name,
                style = MaterialTheme.typography.titleMedium,
                color = DocColors.Foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${Capabilities.label(format)} · shared on its own · ${if (root.canEdit) "editable" else "view only"}",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 16.dp)
    }
}
