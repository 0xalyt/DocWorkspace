package com.docworkspace.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.docworkspace.app.core.BatchOperations
import com.docworkspace.app.core.Capabilities
import com.docworkspace.app.core.CopyIntegrity
import com.docworkspace.app.core.CountFormat
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.DocumentStateResolver
import com.docworkspace.app.core.EntryRefresh
import com.docworkspace.app.core.ExternalEditPolicy
import com.docworkspace.app.core.FolderPaging
import com.docworkspace.app.core.FolderStatsFormat
import com.docworkspace.app.core.LivePollTiming
import com.docworkspace.app.core.ShareSearch
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.core.TextDetection
import com.docworkspace.app.core.Tone
import com.docworkspace.app.core.VersionPreviewPolicy
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.ExternalEditEntity
import com.docworkspace.app.data.MirrorEntity
import com.docworkspace.app.data.OutboxEntity
import com.docworkspace.app.sync.MirrorEngine
import com.docworkspace.app.data.Repository
import com.docworkspace.app.data.ThumbnailMemory
import com.docworkspace.app.net.AllFilesResponse
import com.docworkspace.app.net.EntryDto
import com.docworkspace.app.net.FailureKind
import com.docworkspace.app.net.FolderStatsDto
import com.docworkspace.app.net.HostFailure
import com.docworkspace.app.net.RootDto
import com.docworkspace.app.net.SearchResponse
import com.docworkspace.app.net.VersionContentDto
import com.docworkspace.app.net.VersionDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val TREE_PAGE_SIZE = 800

private data class PendingExport(
    val entry: EntryDto,
    val localPath: String?,
    val draftBytes: ByteArray?,
    val expectedSha256: String,
)

private data class ScrollRestore(
    val rootId: String,
    val dir: String,
    val index: Int,
    val offset: Int,
)

private fun applyExifOrientation(bitmap: Bitmap, file: java.io.File): Bitmap {
    val orientation = try {
        android.media.ExifInterface(file.absolutePath).getAttributeInt(
            android.media.ExifInterface.TAG_ORIENTATION,
            android.media.ExifInterface.ORIENTATION_NORMAL,
        )
    } catch (_: Exception) {
        android.media.ExifInterface.ORIENTATION_NORMAL
    }
    val matrix = android.graphics.Matrix()
    when (orientation) {
        android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        android.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        android.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(-90f)
            matrix.postScale(-1f, 1f)
        }
        android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return bitmap
    }
    return try {
        val oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (oriented != bitmap) bitmap.recycle()
        oriented
    } catch (_: Exception) {
        bitmap
    }
}

private fun decodeSampledBitmap(file: java.io.File, maxDimension: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxDimension || bounds.outHeight / (sample * 2) >= maxDimension) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
    return applyExifOrientation(decoded, file)
}

@Composable
private fun BrowsePathHeader(
    eyebrow: String,
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(
            icon = DocIconKind.Back,
            label = "Back to the parent folder",
            onClick = onBack,
        )
        Column(
            Modifier
                .weight(1f)
                .padding(start = 2.dp, end = 8.dp),
        ) {
            Text(
                text = eyebrow,
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 23.sp, lineHeight = 28.sp),
                color = DocColors.Foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
                // This sentence carries the connection truth ("PC unreachable ·
                // showing verified copies on this phone"); one line truncates
                // it into half a fact.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}

@Composable
private fun BrowseHeaderActions(
    canCreate: Boolean,
    onCreate: () -> Unit,
    selectionMode: Boolean,
    canSelect: Boolean,
    onToggleSelection: () -> Unit,
    showKeepAction: Boolean,
    keepLabel: String,
    canKeep: Boolean,
    onKeepShare: () -> Unit,
    syncing: Boolean,
    onSync: () -> Unit,
) {
    var actionsOpen by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (canCreate) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(DocRadii.pill))
                    .semantics { contentDescription = "Create or import on the PC" }
                    .pressable(label = "Create or import on the PC", onClick = onCreate),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(DocRadii.pill))
                        .background(DocColors.Ink),
                    contentAlignment = Alignment.Center,
                ) {
                    DocIcon(DocIconKind.Plus, DocColors.OnInk, size = 16.dp, strokeWidth = 2f)
                }
            }
        }
        Box {
            IconAction(
                icon = DocIconKind.More,
                label = "File actions",
                onClick = { actionsOpen = true },
            )
            DropdownMenu(
                expanded = actionsOpen,
                onDismissRequest = { actionsOpen = false },
                modifier = Modifier
                    .clip(RoundedCornerShape(DocRadii.xl))
                    .background(DocColors.Elevated),
            ) {
                if (canCreate) {
                    DropdownMenuItem(
                        text = { Text("New file or folder") },
                        onClick = {
                            actionsOpen = false
                            onCreate()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(if (selectionMode) "Done selecting" else "Select items") },
                    enabled = canSelect,
                    onClick = {
                        actionsOpen = false
                        onToggleSelection()
                    },
                )
                if (showKeepAction) {
                    DropdownMenuItem(
                        text = { Text(keepLabel) },
                        enabled = canKeep,
                        onClick = {
                            actionsOpen = false
                            onKeepShare()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(if (syncing) "Syncing…" else "Sync now") },
                    enabled = !syncing,
                    onClick = {
                        actionsOpen = false
                        onSync()
                    },
                )
            }
        }
    }
}

@Composable
internal fun rememberEntryThumb(entry: EntryDto, repo: Repository, edge: Int = 0): Bitmap? {
    val capability = Capabilities.resolve(entry.capability, entry.name)
    return rememberImageThumb(
        fileId = entry.fileId,
        rev = entry.rev,
        isImage = !entry.isDir && capability == "image",
        missing = entry.missing,
        repo = repo,
        edge = edge,
    )
}

@Composable
internal fun rememberImageThumb(
    fileId: String?,
    rev: Long,
    isImage: Boolean,
    missing: Boolean,
    repo: Repository,
    edge: Int = 0,
): Bitmap? {
    val canThumb = isImage && !missing && fileId != null && rev > 0
    val bitmap by produceState<Bitmap?>(initialValue = null, fileId, rev, canThumb, edge) {
        if (!canThumb || fileId == null) return@produceState
        val key = ThumbnailMemory.key(fileId, rev, edge)
        ThumbnailMemory.get(key)?.let {
            value = it
            return@produceState
        }
        val decoded = withContext(Dispatchers.IO) {
            val cached = repo.cached(fileId)
            val local = cached
                ?.takeIf { it.rev == rev && it.size >= 0 }
                ?.localPath
                ?.let { path -> java.io.File(path) }
            var decodedBitmap: Bitmap? = null
            if (local != null && cached != null && local.isFile && local.length() == cached.size) {
                val intact = cached.localSha256.length == 64 && local.inputStream().use { input -> CopyIntegrity.hash(input) }.equals(cached.localSha256, ignoreCase = true)
                if (intact) decodedBitmap = decodeSampledBitmap(local, if (edge > 0) edge else 192)
            }
            if (decodedBitmap == null) {
                val file = repo.thumbnailFile(fileId, rev, if (edge > 0) edge else com.docworkspace.app.core.ThumbnailCache.ROW_EDGE)
                decodedBitmap = file?.let { thumbFile ->
                    val decoded = BitmapFactory.decodeFile(thumbFile.absolutePath)
                    if (decoded == null) thumbFile.delete()
                    decoded
                }
            }
            decodedBitmap
        }
        if (decoded != null) {
            ThumbnailMemory.put(key, decoded)
            value = decoded
        }
    }
    return bitmap
}

/**
 * A document as a face, not a row: the grid answer. Images paint their real
 * derived thumbnail; everything else wears its family tile at reading
 * distance. Cards stay unboxed until pressed or selected — chrome that is
 * always on means nothing.
 */
@Composable
private fun BrowseCard(
    entry: EntryDto,
    repo: Repository,
    state: DocState?,
    offlinePrepared: Boolean,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onDetails: () -> Unit,
    onToggleSelect: (() -> Unit)?,
) {
    val capability = Capabilities.resolve(entry.capability, entry.name)
    val thumb = rememberEntryThumb(entry, repo, edge = 384)
    val face = fileTypeFace(entry.name, capability, entry.isDir)
    val dark = (0.2126f * DocColors.Background.red + 0.7152f * DocColors.Background.green + 0.0722f * DocColors.Background.blue) < 0.35f
    Column(
        Modifier
            .padding(5.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) DocColors.AccentSoft else androidx.compose.ui.graphics.Color.Transparent)
            .pressable(
                label = if (selectionMode) "Select ${entry.name}" else "Open ${entry.name}",
                onLongClick = onToggleSelect,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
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
            } else {
                val fileId = entry.fileId
                val snippet = if (entry.isDir || fileId == null) null else rememberContentSnippet(fileId, entry.rev, entry.name, capability, repo)
                if (!snippet.isNullOrBlank()) {
                    ContentSnippetFace(snippet.orEmpty(), face, dark)
                } else {
                    DocIcon(
                        kind = if (entry.isDir) DocIconKind.Folder else fileIcon(capability),
                        tint = androidx.compose.ui.graphics.Color(if (dark) face.darkFg else face.lightFg),
                        size = 46.dp,
                        strokeWidth = 1.35f,
                    )
                }
            }
            if (offlinePrepared) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .size(16.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(DocColors.Background),
                    contentAlignment = Alignment.Center,
                ) {
                    DocIcon(DocIconKind.Check, DocColors.Accent, size = 10.dp, strokeWidth = 2f)
                }
            }
            // Rows carry their details on a trailing affordance; cards carry it
            // here, top-end of the face, so long-press can mean select exactly
            // as it does in the list.
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(2.dp)
                    .size(30.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .semantics { contentDescription = "Details for ${entry.name}" }
                    .pressable(label = "Details for ${entry.name}", onClick = onDetails),
                contentAlignment = Alignment.Center,
            ) {
                // On a photograph a bare glyph is chrome scattered on the
                // content — and faint ink on a vivid face is simply invisible.
                // The affordance wears the same paper chip the selection check
                // does, so it reads as interface on any image.
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(DocColors.Background.copy(alpha = 0.88f)),
                    contentAlignment = Alignment.Center,
                ) {
                    DocIcon(DocIconKind.More, DocColors.Muted, size = 14.dp)
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            breakingName(entry.name),
            style = MaterialTheme.typography.bodySmall,
            color = DocColors.Foreground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            when {
                // A conflict outranks every other fact about the file: the
                // person must decide before anything else can move. Rows say
                // it with a pill; the card's only line of prose carries it.
                state == DocState.CONFLICT -> "Needs a decision"
                entry.missing -> "Missing · open to restore"
                entry.isDir -> {
                    if (entry.mtime > 0) "Folder · " + fileDate(entry.mtime) else "Folder"
                }
                else -> Capabilities.label(capability) + " · " + StoragePolicy.formatBytes(entry.size)
            },
            style = MaterialTheme.typography.labelSmall,
            color = when {
                state == DocState.CONFLICT -> DocColors.Danger
                entry.missing -> DocColors.Warning
                else -> DocColors.Faint
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BrowseVisual(entry: EntryDto, repo: Repository) {
    val capability = Capabilities.resolve(entry.capability, entry.name)
    val fileId = entry.fileId
    val canThumb = !entry.isDir && !entry.missing && capability == "image" && fileId != null && entry.rev > 0
    val bitmap by produceState<Bitmap?>(initialValue = null, fileId, entry.rev, canThumb) {
        if (!canThumb || fileId == null) return@produceState
        val key = ThumbnailMemory.key(fileId, entry.rev)
        ThumbnailMemory.get(key)?.let {
            value = it
            return@produceState
        }
        val decoded = withContext(Dispatchers.IO) {
            // A verified offline copy can paint its own preview when the PC is
            // unreachable. Bounds-only measurement plus power-of-two sampling
            // keeps a multi-megapixel original from being decoded at full size.
            val cached = repo.cached(fileId)
            val local = cached
                ?.takeIf { it.rev == entry.rev && it.size >= 0 }
                ?.localPath
                ?.let { path -> java.io.File(path) }
            var decodedBitmap: Bitmap? = null
            if (local != null && cached != null && local.isFile && local.length() == cached.size) {
                val intact = cached.localSha256.length == 64 && local.inputStream().use { input -> CopyIntegrity.hash(input) }.equals(cached.localSha256, ignoreCase = true)
                if (intact) decodedBitmap = decodeSampledBitmap(local, 192)
            }
            if (decodedBitmap == null) {
                val file = repo.thumbnailFile(fileId, entry.rev)
                decodedBitmap = file?.let { thumbFile ->
                    val decoded = BitmapFactory.decodeFile(thumbFile.absolutePath)
                    if (decoded == null) thumbFile.delete()
                    decoded
                }
            }
            decodedBitmap
        }
        if (decoded != null) {
            ThumbnailMemory.put(key, decoded)
            value = decoded
        }
    }

    val loaded = bitmap
    if (loaded != null) {
        Box(
            Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(9.dp))
                .border(1.dp, DocColors.Border.copy(alpha = 0.72f), RoundedCornerShape(9.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(9.dp)),
                contentScale = ContentScale.Crop,
            )
        }
    } else {
        FileTypeTile(name = entry.name, capability = capability, isDir = entry.isDir)
    }
}

/**
 * The quiet tinted tile that gives each format family its scannable identity.
 * Color lives only here in the row — never in the text — so the list stays
 * calm while types become glanceable. Paper-compatible tints in both themes.
 */
@Composable
fun FileTypeTile(name: String, capability: String, isDir: Boolean, size: androidx.compose.ui.unit.Dp = 38.dp) {
    val face = fileTypeFace(name, capability, isDir)
    val dark = (0.2126f * DocColors.Background.red + 0.7152f * DocColors.Background.green + 0.0722f * DocColors.Background.blue) < 0.35f
    val bg = Color(if (dark) face.darkBg else face.lightBg)
    val fg = Color(if (dark) face.darkFg else face.lightFg)
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        DocIcon(
            kind = if (isDir) DocIconKind.Folder else fileIcon(capability),
            tint = fg,
            size = (size.value * 0.52f).dp,
        )
    }
}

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
    // False while a large folder is still arriving in pages. Partial rows may
    // be shown, but counts and empty states must wait for completeness.
    var listingComplete by remember { mutableStateOf(true) }
    var folderTotalCount by remember { mutableStateOf<Int?>(null) }
    var nextPageAfter by remember { mutableStateOf<String?>(null) }
    var loadingMore by remember { mutableStateOf(false) }
    var continuationError by remember { mutableStateOf<HostFailure?>(null) }
    var minimumLoadedCount by remember { mutableStateOf(0) }
    var loadedLocation by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingScrollRestore by remember { mutableStateOf<ScrollRestore?>(null) }
    val seenListingPaths = remember { mutableSetOf<String>() }
    // List or grid: the person's spatial preference for every folder, remembered
    // on the device. Grid is how visual collections want to be seen; list is how
    // dense working sets want to be scanned.
    val browseViewContext = LocalContext.current
    val browseViewPrefs = remember { browseViewContext.getSharedPreferences("docworkspace", android.content.Context.MODE_PRIVATE) }
    var gridMode by remember { mutableStateOf(browseViewPrefs.getBoolean("browse_grid", false)) }
    // One state per mode. A single grid state carries measurement data for
    // the spans it was born with; mutating every item's span underneath it on
    // a mode switch crashes placement outright or silently drops rows. Each
    // mode gets a state that only ever knows its own geometry.
    val folderListState = remember(gridMode) { androidx.compose.foundation.lazy.grid.LazyGridState() }
    // One generation per requested folder load. A slow answer for the folder
    // the person just left must never overwrite the folder they are looking
    // at now, which is how a deleted row used to reappear after a refresh.
    var loadGeneration by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<HostFailure?>(null) }
    var states by remember { mutableStateOf<Map<String, DocState>>(emptyMap()) }
    var offlinePreparedById by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var offline by remember { mutableStateOf<List<CacheEntry>>(emptyList()) }
    var progress by remember { mutableStateOf<Map<String, Float>>(emptyMap()) }
    // At most 50 progress updates per download, instead of one per 64 KiB chunk.
    val progressReported = remember { java.util.concurrent.ConcurrentHashMap<String, Float>() }
    var pendingKeep by remember { mutableStateOf<EntryDto?>(null) }
    var detail by remember { mutableStateOf<EntryDto?>(null) }
    // Rename, move and delete are named after the PC's own rules. Each one
    // waits for the PC's answer before the list changes.
    var renaming by remember { mutableStateOf<EntryDto?>(null) }
    var moving by remember { mutableStateOf<EntryDto?>(null) }
    var deleting by remember { mutableStateOf<EntryDto?>(null) }
    var copying by remember { mutableStateOf<EntryDto?>(null) }
    // Non-empty while a change is in flight. The button row goes quiet and the
    // sheet says what is happening, so a slow PC never looks like a dead tap.
    var changeBusy by remember { mutableStateOf("") }
    var detailCached by remember { mutableStateOf<CacheEntry?>(null) }
    var detailState by remember { mutableStateOf<DocState?>(null) }
    var detailHasDraft by remember { mutableStateOf(false) }
    // Version history is fetched only for the open document. Null means the PC
    // has not answered yet; an empty list is a true empty history.
    var detailVersions by remember { mutableStateOf<List<VersionDto>?>(null) }
    var detailSnapshotMaxBytes by remember { mutableStateOf(0L) }
    var detailVersionsError by remember { mutableStateOf<String?>(null) }
    var detailFolderStats by remember { mutableStateOf<FolderStatsDto?>(null) }
    var detailFolderStatsLoading by remember { mutableStateOf(false) }
    var detailFolderStatsError by remember { mutableStateOf<String?>(null) }
    var detailFolderStatsGeneration by remember { mutableStateOf(0) }
    var versionPreview by remember { mutableStateOf<VersionContentDto?>(null) }
    var versionPreviewFor by remember { mutableStateOf("") }
    var versionMessage by remember { mutableStateOf<String?>(null) }
    var versionBusy by remember { mutableStateOf("") }
    var restoreTarget by remember { mutableStateOf<VersionDto?>(null) }
    // A restore can commit on the PC while its answer is lost in transit. The
    // operation id survives the failed attempt in memory so trying again asks
    // the PC for the same outcome instead of minting another revision.
    var restoreOpIds by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var query by remember { mutableStateOf("") }
    // All | text | pdf | image | office | offline. Never hides a type: ``All``
    // still lists unknown formats with an honest label.
    var typeFilter by remember { mutableStateOf("all") }
    var sort by remember { mutableStateOf("name") }
    // Folder search reads the rows already on screen. Share search is explicit:
    // only that scope downloads the flat inventory, and its truncated state is
    // shown instead of pretending the search covered everything.
    var searchScope by remember { mutableStateOf("folder") }
    var shareInventory by remember { mutableStateOf<AllFilesResponse?>(null) }
    var shareInventoryRoot by remember { mutableStateOf<String?>(null) }
    var shareInventoryLoading by remember { mutableStateOf(false) }
    var shareInventoryError by remember { mutableStateOf<String?>(null) }
    var shareInventoryGeneration by remember { mutableStateOf(0) }
    // Indexed name/path/content results from the PC. Null means unavailable or
    // not yet answered; the local inventory remains the name-only fallback.
    var shareContentSearch by remember { mutableStateOf<SearchResponse?>(null) }
    var shareContentLoading by remember { mutableStateOf(false) }
    var shareContentError by remember { mutableStateOf<String?>(null) }
    // What the phone's own copies can answer when the PC cannot. Null until a
    // share search has actually failed; empty means even the copies had nothing.
    var offlineCopyResults by remember { mutableStateOf<List<EntryDto>?>(null) }
    var offlineSnippets by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(query) {
        val text = query.trim()
        if (text.isEmpty()) {
            offlineSnippets = emptyMap()
        } else {
            kotlinx.coroutines.delay(250)
            offlineSnippets = withContext(Dispatchers.IO) {
                repo.searchOfflineContent(text).associate { it.fileId to it.snippet }
            }
        }
    }
    var shareSearchRefresh by remember { mutableStateOf(0) }
    // Multi-selection covers files and folders. Document-only actions such as
    // offline keeping still hide themselves when a folder is selected.
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectionMode by remember { mutableStateOf(false) }
    var batchKeepTargets by remember { mutableStateOf<List<EntryDto>?>(null) }
    var batchDeleteTargets by remember { mutableStateOf<List<EntryDto>?>(null) }
    var batchMoveTargets by remember { mutableStateOf<List<EntryDto>?>(null) }
    var batchCopyTargets by remember { mutableStateOf<List<EntryDto>?>(null) }
    // Missing rows are real, but one folder full of them made the list look
    // broken. They get one honest summary line that opens the full list.
    var showMissing by remember { mutableStateOf(false) }
    var restoringMissing by remember { mutableStateOf<Set<String>>(emptySet()) }
    // New files/folders exist as durable outbox rows before the PC sees them.
    var pendingCreates by remember { mutableStateOf<List<OutboxEntity>>(emptyList()) }
    var replacementUploadProgress by remember { mutableStateOf<Map<String, Float>>(emptyMap()) }
    var pendingCreateGeneration by remember { mutableStateOf(0) }
    var renameCreateTarget by remember { mutableStateOf<OutboxEntity?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var importBusy by remember { mutableStateOf("") }
    var exportRequest by remember { mutableStateOf<PendingExport?>(null) }
    var exportBusy by remember { mutableStateOf("") }
    var exportPhase by remember { mutableStateOf("") }
    // Durable write-back sessions in other apps. Their bytes are scanned when
    // the app returns to the foreground; this list is never guessed from time.
    var externalEdits by remember { mutableStateOf<List<ExternalEditEntity>>(emptyList()) }
    var externalBusy by remember { mutableStateOf("") }
    var externalSendTarget by remember { mutableStateOf<ExternalEditEntity?>(null) }
    var externalDiscardTarget by remember { mutableStateOf<ExternalEditEntity?>(null) }
    // Keeping the whole share on the phone: one durable job, shown as a strip
    // under the header so progress is visible without opening anything.
    var showShareSync by remember { mutableStateOf(false) }
    var shareJob by remember { mutableStateOf<MirrorEntity?>(null) }
    var sharePlan by remember { mutableStateOf<MirrorEngine.Plan?>(null) }
    var sharePlanning by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val currentPath = rememberUpdatedState(path)
    val currentSearchScope = rememberUpdatedState(searchScope)
    val currentQuery = rememberUpdatedState(query)

    val layout = DocLayout.current
    val wide = layout.supportsTwoPane

    fun loadFolderStats(entry: EntryDto) {
        val owner = rootId
        detailFolderStats = null
        detailFolderStatsError = null
        detailFolderStatsGeneration += 1
        val generation = detailFolderStatsGeneration
        if (owner == null) {
            detailFolderStatsLoading = false
            detailFolderStatsError = "Connect to your PC to count this folder."
            return
        }
        detailFolderStatsLoading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.folderStats(owner, entry.relPath.ifBlank { entry.name }) }
            if (detail?.relPath == entry.relPath && generation == detailFolderStatsGeneration) {
                detailFolderStatsLoading = false
                detailFolderStatsError = null
                result.onSuccess { detailFolderStats = it }
                    .onFailure { detailFolderStatsError = HostFailure.from(it).detail }
            }
        }
    }

    LaunchedEffect(rootId, path) {
        controller.rememberBrowseLocation(rootId, path.joinToString("/"))
        showMissing = false
        selectedPaths = emptySet()
        selectionMode = false
    }


    suspend fun loadShareJob() {
        val id = rootId
        val dir = path.joinToString("/")
        val scopedJob = withContext(Dispatchers.IO) {
            id?.let { repo.mirrorJob(it, dir) }
        }
        // Folder navigation can overlap this read. A job from the previous
        // directory is real data, but it is not evidence about the directory
        // now on screen.
        if (rootId == id && path.joinToString("/") == dir) {
            shareJob = scopedJob
        }
    }

    LaunchedEffect(rootId, path.joinToString("/"), controller.lastSyncedAt) {
        loadShareJob()
    }

    // A running pass rewrites its own row as each file lands. This poll only
    // reads, so watching progress never competes with the transfer.
    LaunchedEffect(shareJob?.state, rootId) {
        while (shareJob?.state == MirrorEngine.STATE_RUNNING || shareJob?.state == MirrorEngine.STATE_QUEUED) {
            kotlinx.coroutines.delay(700)
            loadShareJob()
        }
    }

    suspend fun loadStates(list: List<EntryDto>) {
        val ids = list.filter { !it.isDir }.mapNotNull { it.fileId }
        val snapshot = withContext(Dispatchers.IO) {
            repo.stateSnapshotFor(ids)
        }
        states = states + snapshot.states
        offlinePreparedById = offlinePreparedById + snapshot.states.keys.associateWith { it in snapshot.offlinePrepared }
    }

    suspend fun loadOffline() {
        offline = withContext(Dispatchers.IO) {
            repo.availableCachedEntries().sortedWith(
                compareByDescending<CacheEntry> { it.pinned }.thenBy { it.name.lowercase() },
            )
        }
    }

    suspend fun loadPendingCreates() {
        val generation = ++pendingCreateGeneration
        val visibleRoot = rootId
        val visibleDir = path.joinToString("/")
        val rows = withContext(Dispatchers.IO) { repo.pendingCreates() }
            .filter { com.docworkspace.app.core.PendingCreate.belongsIn(it.rootId, it.dirPath, visibleRoot, visibleDir) }
        val replacementProgress = withContext(Dispatchers.IO) { repo.replacementUploadProgress() }
        if (generation == pendingCreateGeneration) {
            pendingCreates = rows
            replacementUploadProgress = replacementProgress
        }
    }

    // Queued creates belong to one exact destination. Changing folders must not
    // carry their rows into an unrelated share or directory.
    LaunchedEffect(rootId, path) {
        loadPendingCreates()
    }

    suspend fun loadExternalEdits(scanBytes: Boolean = false) {
        externalEdits = withContext(Dispatchers.IO) {
            if (scanBytes) repo.refreshExternalEdits() else repo.externalEdits()
        }
    }

    // The first composition scans bytes because the app may have been restored
    // directly into Browse; later scans are driven by the foreground controller.
    LaunchedEffect(Unit) { loadExternalEdits(scanBytes = true) }
    LaunchedEffect(controller.externalEditScanVersion) { loadExternalEdits() }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val ownerId = rootId
        if (ownerId == null) {
            controller.setNotice(
                "Nothing to import into",
                "Choose a shared folder on your PC first.",
                Tone.WARNING,
            )
            return@rememberLauncherForActivityResult
        }
        val ownerName = roots.firstOrNull { it.rootId == ownerId }?.name ?: "your PC"
        val destination = path.joinToString("/")
        importBusy = if (uris.size == 1) {
            "Copying 1 file safely on this phone…"
        } else {
            "Copying ${uris.size} files safely on this phone…"
        }
        scope.launch {
            val report = withContext(Dispatchers.IO) {
                repo.queueImportFiles(ownerId, destination, uris)
            }
            importBusy = ""
            loadPendingCreates()
            val failureText = if (report.failed.isEmpty()) {
                ""
            } else {
                report.failed.take(3).joinToString("\n") { "• ${it.name}: ${it.reason}" } +
                    if (report.failed.size > 3) "\n• ${report.failed.size - 3} more" else ""
            }
            val title = when {
                report.queued > 0 && report.failed.isNotEmpty() -> "Some files are waiting for Windows"
                report.queued > 0 -> if (report.queued == 1) "File saved on this phone" else "Files saved on this phone"
                else -> "Nothing was imported"
            }
            val body = buildString {
                if (report.queued > 0) {
                    append(
                        if (report.queued == 1) {
                            "1 file was copied byte-for-byte and queued for $ownerName"
                        } else {
                            "${report.queued} files were copied byte-for-byte and queued for $ownerName"
                        },
                    )
                    if (destination.isNotBlank()) append(" / $destination")
                    append(". Nothing is claimed as created until the PC confirms.")
                }
                if (failureText.isNotBlank()) {
                    if (isNotEmpty()) append("\n\nNot queued:\n")
                    append(failureText)
                }
            }
            if (report.queued > 0 && report.failed.isEmpty()) {
                controller.showTransient(
                    if (report.queued == 1) "1 file saved on this phone" else "${report.queued} files saved on this phone",
                )
            }
            // Successful imports are already visible as durable pending-create
            // rows. Reserve the blocking dialog for a failure or for the case
            // where nothing entered the queue at all.
            if (report.failed.isNotEmpty() || report.queued == 0) {
                controller.setNotice(
                    title,
                    body,
                    if (report.failed.isNotEmpty()) Tone.WARNING else Tone.INFO,
                )
            }
            if (report.queued > 0) controller.syncNow(announce = false)
        }
    }

    fun needsCompleteListing(): Boolean =
        FolderPaging.requiresCompleteListing(query, typeFilter, sort, searchScope == "share" && query.isNotBlank())

    fun failListing(generation: Int, failure: HostFailure, preserveLoadedRows: Boolean = false) {
        if (generation != loadGeneration) return
        if (preserveLoadedRows) {
            continuationError = failure
            loadingMore = false
            return
        }
        error = failure
        entries = emptyList()
        loading = false
        loadingMore = false
        listingComplete = true
        nextPageAfter = null
        pendingScrollRestore = null
    }

    fun continueListing(id: String, dir: String) {
        if (loadingMore || listingComplete) return
        val generation = loadGeneration
        loadingMore = true
        scope.launch {
            while (generation == loadGeneration && !listingComplete) {
                if (rootId != id || path.joinToString("/") != dir) break
                val after = nextPageAfter
                if (after == null) {
                    failListing(
                        generation,
                        HostFailure(
                            kind = FailureKind.CONTRACT,
                            title = "The PC stopped the folder listing early",
                            detail = "It said more rows exist but did not say where to continue. Nothing was changed on the PC or this phone.",
                            action = "Refresh this folder. If it happens again, export diagnostics from Settings.",
                            canRetry = true,
                        ),
                        preserveLoadedRows = true,
                    )
                    break
                }
                val result = withContext(Dispatchers.IO) {
                    repo.tree(id, dir, after = after, limit = TREE_PAGE_SIZE)
                }
                if (generation != loadGeneration) break
                if (rootId != id || path.joinToString("/") != dir) break
                val page = result.getOrElse {
                    failListing(generation, HostFailure.from(it), preserveLoadedRows = true)
                    return@launch
                }
                folderTotalCount = page.totalCount
                val fresh = page.entries.filter { seenListingPaths.add(it.relPath) }
                entries = entries + fresh
                continuationError = null
                loadStates(fresh)
                if (!page.hasMore) {
                    listingComplete = true
                    nextPageAfter = null
                } else {
                    nextPageAfter = page.nextAfter
                }
                // Ordinary Name browsing fetches exactly the next visible page.
                // Filters and Recent/Size ordering need complete evidence, while
                // a refresh first restores however many pages were already on
                // screen so a deep reader is not thrown back to the first page.
                if (!needsCompleteListing() && entries.size >= minimumLoadedCount) break
            }
            if (generation == loadGeneration) loadingMore = false
        }
    }

    fun loadDir(id: String, dir: String, showLoading: Boolean = true): kotlinx.coroutines.Job {
        val generation = ++loadGeneration
        val sameListing = loadedLocation == (id to dir)
        val previouslyLoaded = if (sameListing) entries.size else 0
        pendingScrollRestore = if (sameListing && entries.isNotEmpty()) {
            ScrollRestore(
                rootId = id,
                dir = dir,
                index = folderListState.firstVisibleItemIndex,
                offset = folderListState.firstVisibleItemScrollOffset,
            )
        } else {
            null
        }
        if (showLoading) loading = true
        error = null
        if (showLoading) entries = emptyList()
        listingComplete = false
        folderTotalCount = null
        nextPageAfter = null
        continuationError = null
        // The first page is in flight too. A deep-scroll continuation must not
        // race ahead of it and mistake the missing cursor for a broken contract.
        loadingMore = true
        minimumLoadedCount = previouslyLoaded
        seenListingPaths.clear()
        return scope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.tree(id, dir, after = null, limit = TREE_PAGE_SIZE)
            }
            // A newer load has superseded this one, or the person navigated
            // away meanwhile: drop the stale answer instead of showing it.
            if (generation != loadGeneration) return@launch
            if (rootId != id || path.joinToString("/") != dir) return@launch
            val page = result.getOrElse {
                failListing(generation, HostFailure.from(it))
                return@launch
            }
            folderTotalCount = page.totalCount
            val fresh = page.entries.filter { seenListingPaths.add(it.relPath) }
            entries = fresh
            loadedLocation = id to dir
            loadStates(fresh)
            loading = false
            loadingMore = false
            if (!page.hasMore) {
                listingComplete = true
                nextPageAfter = null
            } else {
                nextPageAfter = page.nextAfter
                if (needsCompleteListing() || minimumLoadedCount > fresh.size) continueListing(id, dir)
            }
        }
    }

    // Name order is already the host's global page order, so it can be lazy.
    // Once the person asks for a local filter or an ordering the host does not
    // own, truthful results require the rest of the folder; load it then rather
    // than making every casual browse pay that cost.
    LaunchedEffect(query, typeFilter, sort, listingComplete, rootId, path) {
        val id = rootId
        if (id != null && needsCompleteListing() && !listingComplete) {
            continueListing(id, path.joinToString("/"))
        }
    }

    // Reloading for a live change must not throw a deep reader back to the end
    // of the first page. Wait until the previously loaded depth is present and
    // composed, then restore the exact lazy-list position captured before reload.
    LaunchedEffect(entries.size, minimumLoadedCount, listingComplete, loadingMore) {
        val restore = pendingScrollRestore ?: return@LaunchedEffect
        // While any page is in flight the visible list still contains the old
        // evidence. Restoring then would consume the saved position before the
        // shortened first page had even arrived.
        if (loadingMore) return@LaunchedEffect
        if (entries.size < minimumLoadedCount && !listingComplete) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        if (restore.rootId == rootId && restore.dir == path.joinToString("/") &&
            restore.index < folderListState.layoutInfo.totalItemsCount
        ) {
            folderListState.scrollToItem(restore.index, restore.offset)
        }
        pendingScrollRestore = null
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

    fun loadShareInventory(id: String, force: Boolean = false): kotlinx.coroutines.Job {
        if (!force && shareInventoryRoot == id && shareInventory != null) return scope.launch {}
        val generation = ++shareInventoryGeneration
        shareInventoryLoading = true
        shareInventoryError = null
        return scope.launch {
            val result = withContext(Dispatchers.IO) { repo.shareFiles(id) }
            if (generation != shareInventoryGeneration || rootId != id) return@launch
            shareInventoryLoading = false
            result.onSuccess {
                shareInventory = it
                shareInventoryRoot = id
                shareInventoryError = null
                loadStates(it.files)
            }.onFailure {
                shareInventory = null
                shareInventoryRoot = null
                shareInventoryError = HostFailure.from(it).detail
            }
        }
    }

    LaunchedEffect(rootId, searchScope, query.isNotBlank()) {
        val id = rootId
        if (shareInventoryRoot != id) {
            shareInventory = null
            shareInventoryError = null
            shareContentSearch = null
            shareContentError = null
            offlineCopyResults = null
        }
        if (searchScope == "share" && query.isNotBlank() && id != null) loadShareInventory(id)
    }

    // Debounce typed searches into one bounded indexed request. Cancellation
    // keeps an older answer from being presented as the answer to newer text.
    LaunchedEffect(rootId, searchScope, query, shareSearchRefresh) {
        val id = rootId
        val text = query.trim()
        if (searchScope != "share" || text.isEmpty() || id == null) {
            shareContentSearch = null
            shareContentError = null
            shareContentLoading = false
            offlineCopyResults = null
            return@LaunchedEffect
        }
        shareContentLoading = true
        shareContentError = null
        kotlinx.coroutines.delay(350)
        val result = withContext(Dispatchers.IO) { repo.searchShare(id, text) }
        shareContentLoading = false
        result.onSuccess {
            shareContentSearch = it
            shareContentError = null
            offlineCopyResults = null
            loadStates(it.results.map { hit -> hit.toEntry() })
        }.onFailure {
            shareContentSearch = null
            shareContentError = HostFailure.from(it).detail
            // The PC cannot answer, but copies on this phone still can. What
            // they answer is evidence, not the share — the status line says so.
            val copiesAnswer = withContext(Dispatchers.IO) { repo.offlineCopySearch(id, text) }
            offlineCopyResults = copiesAnswer
            loadStates(copiesAnswer)
        }
    }

    LaunchedEffect(Unit) {
        // Share metadata is a last-known snapshot, not authorization. Seeding
        // it before the network answer lets offline creation keep the same
        // destination and edit restrictions after a cold start.
        val remembered = withContext(Dispatchers.IO) { repo.cachedShares() }
        if (roots.isEmpty() && remembered.isNotEmpty()) {
            roots = remembered
            if (rootId == null) rootId = remembered.firstOrNull()?.rootId
        }
        loadAll()
        loadPendingCreates()
    }


    // The PC watches approved locations and updates its index within seconds.
    // While this screen is open, hold one tiny long-poll; a fingerprint change
    // refreshes the visible listing without a progress skeleton. Older hosts
    // ignore the wait parameters and answer immediately, so the pacing guard
    // preserves the previous five-second fallback rather than spinning.
    LaunchedEffect(rootId) {
        val id = rootId ?: return@LaunchedEffect
        var baseline = ""
        var waitFailures = 0
        while (true) {
            val started = System.nanoTime()
            val state = withContext(Dispatchers.IO) {
                repo.liveIndexState(id, since = baseline, waitMs = LivePollTiming.WAIT_MS)
            }
            if (state == null) {
                waitFailures += 1
                // A long-poll failure is the earliest evidence that the PC may
                // be gone — often tens of seconds before the periodic probe is
                // due. Check now so the header stops claiming "live" sooner.
                controller.checkConnection()
                kotlinx.coroutines.delay(LivePollTiming.failureDelayMs(waitFailures))
                continue
            }
            waitFailures = 0
            val hadBaseline = baseline.isNotEmpty()
            val changed = hadBaseline && baseline != state.fingerprint
            baseline = state.fingerprint
            if (changed) {
                loadDir(id, currentPath.value.joinToString("/"), showLoading = false)
                if (currentSearchScope.value == "share" && currentQuery.value.isNotBlank()) {
                    loadShareInventory(id, force = true)
                    shareSearchRefresh += 1
                }
                detail?.takeIf { it.isDir }?.let(::loadFolderStats)
                scope.launch {
                    val shares = withContext(Dispatchers.IO) { repo.roots() }
                    shares.onSuccess { list ->
                        if (rootId == id) roots = list
                    }
                }
                continue
            }
            if (!hadBaseline) continue
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            kotlinx.coroutines.delay(LivePollTiming.unchangedDelayMs(elapsedMs, fallbackMs = 5_000))
        }
    }

    // Large imports and replacement write-backs report durable byte progress in
    // Room. While a sync is running, poll that progress without touching the
    // transfer itself.
    LaunchedEffect(controller.syncing, rootId) {
        while (controller.syncing) {
            kotlinx.coroutines.delay(700)
            loadPendingCreates()
        }
    }

    // A completed sync can bring new PC revisions, so refresh quietly.
    LaunchedEffect(controller.lastSyncedAt) {
        if (controller.lastSyncedAt != null) {
            val id = rootId
            // Sync refreshes share permissions in Room even when the file-index
            // fingerprint does not change; permission-only changes must reach
            // the create/edit affordances too.
            roots = withContext(Dispatchers.IO) { repo.cachedShares() }
            if (id != null) loadDir(id, path.joinToString("/"))
            detail?.takeIf { it.isDir }?.let(::loadFolderStats)
            if (searchScope == "share" && id != null) {
                loadShareInventory(id, force = true)
                shareSearchRefresh += 1
            }
            loadOffline()
            loadPendingCreates()
        }
    }

    fun openDetails(entry: EntryDto) {
        detail = entry
        detailCached = null
        detailState = null
        detailHasDraft = false
        detailVersions = null
        detailSnapshotMaxBytes = 0
        detailVersionsError = null
        detailFolderStats = null
        detailFolderStatsLoading = false
        detailFolderStatsError = null
        versionPreview = null
        versionPreviewFor = ""
        versionMessage = null
        versionBusy = ""
        if (entry.isDir) {
            loadFolderStats(entry)
            return
        }
        val fileId = entry.fileId ?: return
        scope.launch {
            val cached = withContext(Dispatchers.IO) { repo.cached(fileId) }
            val state = withContext(Dispatchers.IO) { repo.stateFor(fileId) }
            val hasDraft = withContext(Dispatchers.IO) { repo.draft(fileId) != null }
            val history = withContext(Dispatchers.IO) { repo.versions(fileId) }
            if (detail?.fileId == fileId) {
                detailCached = cached
                detailState = state
                detailHasDraft = hasDraft
                history.onSuccess {
                    detailVersions = it.versions
                    detailSnapshotMaxBytes = it.snapshotMaxBytes
                }
                    .onFailure {
                        detailVersions = emptyList()
                        detailVersionsError = HostFailure.from(it).detail
                    }
            }
        }
    }

    fun toggleVersionPreview(version: VersionDto) {
        if (versionBusy.isNotEmpty()) return
        if (versionPreviewFor == version.versionId && versionPreview != null) {
            versionPreview = null
            versionPreviewFor = ""
            return
        }
        val fileId = detail?.fileId ?: return
        versionBusy = "preview:${version.versionId}"
        versionMessage = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.versionContent(version.versionId) }
            if (detail?.fileId == fileId) {
                result.onSuccess {
                    versionPreview = it
                    versionPreviewFor = version.versionId
                    if (!it.matchesRecorded) {
                        versionMessage = "This backup no longer matches the PC's record. Do not restore it."
                    }
                }.onFailure {
                    versionPreview = null
                    versionPreviewFor = ""
                    versionMessage = HostFailure.from(it).detail
                }
            }
            versionBusy = ""
        }
    }

    fun beginRestore(version: VersionDto) {
        if (!restoreOpIds.containsKey(version.versionId)) {
            restoreOpIds = restoreOpIds + (version.versionId to UUID.randomUUID().toString())
        }
        restoreTarget = version
    }

    fun restoreVersion(version: VersionDto) {
        val entry = detail ?: return
        val fileId = entry.fileId ?: return
        if (versionBusy.isNotEmpty()) return
        val opId = restoreOpIds[version.versionId] ?: UUID.randomUUID().toString().also {
            restoreOpIds = restoreOpIds + (version.versionId to it)
        }
        versionBusy = "restore:${version.versionId}"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.restoreVersion(fileId, version.versionId, opId)
            }
            versionBusy = ""
            result.onSuccess { outcome ->
                if (outcome.status == "APPLIED") {
                    restoreOpIds = restoreOpIds - version.versionId
                    controller.setNotice(
                        "Version restored",
                        "${entry.name} is now revision ${outcome.newRev} on the PC. The version it replaced is still in history.",
                        Tone.SUCCESS,
                    )
                    loadDir(rootId ?: "", path.joinToString("/")).join()
                    val refreshed = entries.firstOrNull { it.fileId == fileId }
                        ?: entry.copy(rev = outcome.newRev, size = outcome.size)
                    openDetails(refreshed)
                } else {
                    controller.setNotice(
                        "Not restored",
                        outcome.detail ?: outcome.error ?: "The PC refused the restore. Nothing was overwritten.",
                        Tone.WARNING,
                    )
                }
            }.onFailure {
                controller.setNotice(
                    "Not restored",
                    HostFailure.from(it).detail,
                    Tone.DANGER,
                )
            }
        }
    }

    fun toggleSelection(entry: EntryDto) {
        if ((!entry.isDir && entry.fileId == null) || entry.missing) return
        selectionMode = true
        selectedPaths = if (entry.relPath in selectedPaths) {
            selectedPaths - entry.relPath
        } else {
            selectedPaths + entry.relPath
        }
    }

    fun keepSelectedOffline(items: List<EntryDto>) {
        if (changeBusy.isNotEmpty()) return
        val owner = rootId ?: return
        val targets = items.filter { !it.isDir && it.fileId != null && !it.missing }
        if (targets.isEmpty()) return
        batchKeepTargets = null
        changeBusy = "Keeping ${targets.size} documents offline…"
        scope.launch {
            var succeeded = 0
            val failedPaths = mutableSetOf<String>()
            targets.forEach { entry ->
                val fileId = entry.fileId ?: return@forEach
                progressReported.remove(fileId)
                progress = progress + (fileId to 0f)
                val result = withContext(Dispatchers.IO) {
                    repo.download(
                        fileId = fileId,
                        rootId = owner,
                        relPath = entry.relPath,
                        name = entry.name,
                        expectedSize = entry.size,
                        pin = true,
                        onProgress = { fraction ->
                            val last = progressReported[fileId] ?: -1f
                            if (fraction - last >= 0.05f || fraction >= 1f) {
                                progressReported[fileId] = fraction
                                scope.launch { progress = progress + (fileId to fraction) }
                            }
                        },
                    )
                }
                progressReported.remove(fileId)
                progress = progress - fileId
                if (result.success) succeeded += 1 else failedPaths += entry.relPath
            }
            changeBusy = ""
            selectedPaths = failedPaths
            loadDir(owner, path.joinToString("/"))
            if (searchScope == "share") loadShareInventory(owner, force = true)
            loadOffline()
            controller.setNotice(
                if (failedPaths.isEmpty()) "Kept on this phone" else "Offline keeping finished with gaps",
                if (failedPaths.isEmpty()) {
                    "$succeeded document${if (succeeded == 1) "" else "s"} downloaded, verified and protected from cleanup."
                } else {
                    "$succeeded succeeded; ${failedPaths.size} did not download. Those rows stay selected so you can retry."
                },
                if (failedPaths.isEmpty()) Tone.SUCCESS else Tone.WARNING,
            )
        }
    }

    fun deleteSelected(items: List<EntryDto>) {
        if (changeBusy.isNotEmpty()) return
        val owner = rootId ?: return
        val targets = items.filter { !it.missing }
        if (targets.isEmpty()) return
        val noun = BatchOperations.selectionNoun(targets.count { !it.isDir }, targets.count { it.isDir })
        batchDeleteTargets = null
        changeBusy = "Deleting ${targets.size} $noun on the PC…"
        scope.launch {
            var succeeded = 0
            val failedPaths = mutableSetOf<String>()
            var firstError: String? = null
            targets.forEach { entry ->
                val result = withContext(Dispatchers.IO) {
                    repo.deleteEntry(owner, entry.relPath.ifBlank { entry.name })
                }
                if (result.isSuccess) {
                    succeeded += 1
                } else {
                    failedPaths += entry.relPath
                    if (firstError == null) firstError = result.exceptionOrNull()?.message
                }
            }
            changeBusy = ""
            selectedPaths = failedPaths
            loadDir(owner, path.joinToString("/"))
            if (searchScope == "share") loadShareInventory(owner, force = true)
            loadPendingCreates()
            if (failedPaths.isEmpty()) {
                selectionMode = false
                controller.showTransient("Deleted on the PC")
            } else {
                val reason = firstError?.lineSequence()?.firstOrNull()?.take(180)?.let { "\n\nFirst problem: $it" } ?: ""
                controller.setNotice(
                    "Some selected items were not deleted",
                    "$succeeded deleted; ${failedPaths.size} failed. Rows that failed stay selected; nothing else was changed.$reason",
                    Tone.WARNING,
                )
            }
        }
    }

    fun moveSelected(items: List<EntryDto>, destinationInput: String) {
        if (changeBusy.isNotEmpty()) return
        val owner = rootId ?: return
        val targets = items.filter { !it.missing }
        if (targets.isEmpty()) return
        val noun = BatchOperations.selectionNoun(targets.count { !it.isDir }, targets.count { it.isDir })
        val destination = destinationInput.trim().trim('/')
        batchMoveTargets = null
        if (targets.all { BatchOperations.parentDir(it.relPath, it.name) == destination }) {
            controller.showTransient("Already in this folder", Tone.INFO)
            return
        }
        changeBusy = "Moving ${targets.size} $noun on the PC…"
        scope.launch {
            var succeeded = 0
            val failedPaths = mutableSetOf<String>()
            var firstError: String? = null
            targets.forEach { entry ->
                val result = withContext(Dispatchers.IO) {
                    repo.moveEntry(owner, entry.relPath.ifBlank { entry.name }, destination)
                }
                if (result.isSuccess) {
                    succeeded += 1
                } else {
                    failedPaths += entry.relPath
                    if (firstError == null) firstError = result.exceptionOrNull()?.message
                }
            }
            changeBusy = ""
            selectedPaths = failedPaths
            loadDir(owner, path.joinToString("/"))
            if (searchScope == "share") loadShareInventory(owner, force = true)
            if (failedPaths.isEmpty()) {
                selectionMode = false
                controller.showTransient("Moved on the PC")
            } else {
                val reason = firstError?.lineSequence()?.firstOrNull()?.take(180)?.let { "\n\nFirst problem: $it" } ?: ""
                controller.setNotice(
                    "Some selected items were not moved",
                    "$succeeded moved; ${failedPaths.size} failed. Rows that failed stay selected so you can retry.$reason",
                    Tone.WARNING,
                )
            }
        }
    }

    fun copySelected(items: List<EntryDto>, destinationInput: String) {
        if (changeBusy.isNotEmpty()) return
        val owner = rootId ?: return
        val targets = items.filter { !it.missing }
        if (targets.isEmpty()) return
        val noun = BatchOperations.selectionNoun(targets.count { !it.isDir }, targets.count { it.isDir })
        val destination = destinationInput.trim().trim('/')
        batchCopyTargets = null
        changeBusy = "Copying ${targets.size} $noun on the PC…"
        scope.launch {
            var succeeded = 0
            val failedPaths = mutableSetOf<String>()
            var firstError: String? = null
            targets.forEach { entry ->
                val result = withContext(Dispatchers.IO) {
                    repo.copyEntry(
                        owner,
                        entry.relPath.ifBlank { entry.name },
                        BatchOperations.copyName(
                            entry.name,
                            BatchOperations.parentDir(entry.relPath, entry.name),
                            destination,
                            isDir = entry.isDir,
                        ),
                        destination,
                    )
                }
                if (result.isSuccess) {
                    succeeded += 1
                } else {
                    failedPaths += entry.relPath
                    if (firstError == null) firstError = result.exceptionOrNull()?.message
                }
            }
            changeBusy = ""
            selectedPaths = failedPaths
            loadDir(owner, path.joinToString("/"))
            if (searchScope == "share") loadShareInventory(owner, force = true)
            if (failedPaths.isEmpty()) {
                selectionMode = false
                controller.showTransient("Copied on the PC")
            } else {
                val reason = firstError?.lineSequence()?.firstOrNull()?.take(180)?.let { "\n\nFirst problem: $it" } ?: ""
                controller.setNotice(
                    "Some selected items were not copied",
                    "$succeeded copied; ${failedPaths.size} failed. Rows that failed stay selected so you can retry; existing items were not replaced.$reason",
                    Tone.WARNING,
                )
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

    suspend fun ensureLocal(
        entry: EntryDto,
        ownerRootId: String,
        failureTitle: String = "Could not open",
        requireLocalProof: Boolean = false,
    ): CacheEntry? {
        val fileId = entry.fileId ?: return null
        val cached = withContext(Dispatchers.IO) { repo.cached(fileId) }
        if (
            cached != null && java.io.File(cached.localPath).isFile &&
            (!requireLocalProof || cached.localSha256.length == 64)
        ) {
            return cached
        }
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
                failureTitle,
                result.message ?: "The document could not be downloaded.",
                Tone.DANGER,
            )
            return null
        }
        return withContext(Dispatchers.IO) { repo.cached(fileId) }
    }

    fun deleteExportDestination(uri: Uri): Boolean {
        val documentDelete = runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)
        return documentDelete || runCatching {
            context.contentResolver.delete(uri, null, null) > 0
        }.getOrDefault(false)
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val request = exportRequest
        exportRequest = null
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data
        if (request == null || uri == null) {
            controller.setNotice(
                "Copy was not saved",
                "Android did not provide a destination for the file. Nothing was written.",
                Tone.WARNING,
            )
            return@rememberLauncherForActivityResult
        }
        val entry = request.entry
        exportBusy = entry.name
        exportPhase = "saving"
        scope.launch {
            var cleanupFailed = false
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    val source = request.localPath?.let { java.io.File(it) }
                    if (request.draftBytes == null && source?.isFile != true) {
                        error("The verified copy is no longer on this phone.")
                    }
                    val output = context.contentResolver.openOutputStream(uri, "w")
                        ?: error("Android would not open the destination for writing.")
                    val copied = if (request.draftBytes != null) {
                        java.io.ByteArrayInputStream(request.draftBytes).use { input ->
                            output.use { out -> CopyIntegrity.copyAndHash(input, out) }
                        }
                    } else {
                        source!!.inputStream().use { input ->
                            output.use { out -> CopyIntegrity.copyAndHash(input, out) }
                        }
                    }
                    if (!copied.sha256.equals(request.expectedSha256, ignoreCase = true)) {
                        error("The export changed while it was being written.")
                    }
                    val readBackHash = context.contentResolver.openInputStream(uri)?.use { CopyIntegrity.hash(it) }
                        ?: error("Android would not open the saved copy for verification.")
                    if (!readBackHash.equals(request.expectedSha256, ignoreCase = true)) {
                        error("The saved copy did not read back byte-for-byte.")
                    }
                    copied.bytes
                }.onFailure {
                    cleanupFailed = !deleteExportDestination(uri)
                }
            }
            exportBusy = ""
            exportPhase = ""
            written.onSuccess { bytes ->
                val draftNote = if (request.draftBytes != null) {
                    " It includes the unsent phone edit exactly as it was when you chose Save a copy."
                } else {
                    ""
                }
                controller.setNotice(
                    "Copy saved",
                    "${entry.name} was written to the place you chose and read back byte-for-byte (${StoragePolicy.formatBytes(bytes)}).$draftNote The original PC file did not change.",
                    Tone.SUCCESS,
                )
            }.onFailure { error ->
                val cleanupNote = if (cleanupFailed) {
                    " Android did not allow DocWorkspace to remove the incomplete destination, so check the place you chose."
                } else {
                    " Any incomplete destination copy was removed."
                }
                controller.setNotice(
                    "Copy was not saved",
                    (error.message ?: "The destination did not keep the file intact.") + cleanupNote,
                    Tone.DANGER,
                )
            }
        }
    }

    /**
     * Verifies the source before a destination exists. That ordering matters:
     * Android creates the destination document as soon as the picker confirms,
     * so corruption must be refused here rather than cleaned up afterwards.
     */
    fun beginSaveCopy(entry: EntryDto) {
        if (entry.isDir || entry.fileId == null || exportBusy.isNotEmpty() || exportRequest != null) return
        val ownerRootId = rootId
        if (ownerRootId == null) {
            controller.setNotice("Choose a share first", "Open the share that contains this document before saving a copy.", Tone.WARNING)
            return
        }
        exportBusy = entry.name
        exportPhase = "preparing"
        scope.launch {
            val fileId = entry.fileId
            val draft = withContext(Dispatchers.IO) { repo.draft(fileId) }
            val draftBytes = draft?.content?.toByteArray(Charsets.UTF_8)
            var localPath: String? = null
            val expectedSha256 = if (draftBytes != null) {
                withContext(Dispatchers.IO) { CopyIntegrity.hash(java.io.ByteArrayInputStream(draftBytes)) }
            } else {
                val cached = ensureLocal(entry, ownerRootId, failureTitle = "Copy was not saved", requireLocalProof = true)
                if (cached == null) {
                    exportBusy = ""
                    exportPhase = ""
                    return@launch
                }
                val source = java.io.File(cached.localPath)
                if (!source.isFile) {
                    exportBusy = ""
                    exportPhase = ""
                    controller.setNotice("Copy was not saved", "The verified copy is no longer on this phone.", Tone.DANGER)
                    return@launch
                }
                val hash = withContext(Dispatchers.IO) { source.inputStream().use { CopyIntegrity.hash(it) } }
                if (!hash.equals(cached.localSha256, ignoreCase = true)) {
                    exportBusy = ""
                    exportPhase = ""
                    controller.setNotice(
                        "Copy was not saved",
                        "The copy on this phone no longer matches the bytes verified from the PC. Nothing was exported; download it again before saving a copy.",
                        Tone.DANGER,
                    )
                    return@launch
                }
                localPath = cached.localPath
                hash
            }
            exportBusy = ""
            exportPhase = ""
            val capability = Capabilities.resolve(entry.capability, entry.name)
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = Capabilities.externalMime(capability, entry.mime, entry.name)
                putExtra(Intent.EXTRA_TITLE, entry.name)
            }
            exportRequest = PendingExport(
                entry = entry,
                localPath = localPath,
                draftBytes = draftBytes,
                expectedSha256 = expectedSha256,
            )
            runCatching { exportLauncher.launch(intent) }.onFailure {
                exportRequest = null
                controller.setNotice(
                    "Copy was not saved",
                    "Android could not open a document destination picker. Nothing was written.",
                    Tone.WARNING,
                )
            }
        }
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
                controller.setNotice(
                    "Read-only copy opened",
                    "${entry.name} was opened only for viewing. Changes made in that app are not sent back to the PC.",
                    Tone.INFO,
                )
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

    /** Launches the durable staging copy with write access. Reopening never recopies it. */
    fun openExternalEditSession(edit: ExternalEditEntity) {
        val file = java.io.File(edit.stagingPath)
        if (!file.isFile) {
            controller.setNotice(
                "Editing copy is missing",
                "${edit.name} cannot be handed over because its staging copy is gone. The original PC file was not changed.",
                Tone.WARNING,
            )
            return
        }
        val capability = Capabilities.resolve("", edit.name)
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_EDIT)
                .setDataAndType(uri, Capabilities.externalMime(capability, "", edit.name))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            controller.setNotice(
                "No editing app answered",
                "${edit.name} remains saved as a separate editing copy on this phone. Install an editor, or discard the unchanged copy. The PC original was not changed.",
                Tone.WARNING,
            )
        } catch (_: Exception) {
            controller.setNotice(
                "Could not hand this file over",
                "The editing copy remains saved on this phone. The PC original was not changed.",
                Tone.DANGER,
            )
        }
    }

    /** Starts a verified write-back session. The original cached copy is never the file another app edits. */
    fun beginExternalEdit(entry: EntryDto, ownerRootId: String) {
        val fileId = entry.fileId ?: return
        scope.launch {
            externalBusy = entry.name
            val cached = ensureLocal(
                entry,
                ownerRootId,
                failureTitle = "Could not prepare external editing",
                requireLocalProof = true,
            )
            if (cached == null) {
                externalBusy = ""
                return@launch
            }
            val result = withContext(Dispatchers.IO) { repo.beginExternalEdit(fileId, entry.name) }
            externalBusy = ""
            result.onSuccess { start ->
                loadExternalEdits()
                controller.setNotice(
                    if (start.alreadyExisted) "Editing copy reopened" else "Editing copy prepared",
                    if (start.alreadyExisted) {
                        "${entry.name} keeps the bytes already written in the other app. Nothing was overwritten."
                    } else {
                        "${entry.name} was copied byte-for-byte. The other app edits only that copy; the PC file changes only when you send the edited copy back."
                    },
                    Tone.INFO,
                )
                openExternalEditSession(start.edit)
            }.onFailure { error ->
                controller.setNotice(
                    "External editing did not start",
                    error.message ?: "The editing copy could not be prepared safely.",
                    Tone.WARNING,
                )
            }
        }
    }

    fun sendExternalEdit(edit: ExternalEditEntity) {
        externalSendTarget = null
        scope.launch {
            externalBusy = edit.name
            val result = withContext(Dispatchers.IO) { repo.queueExternalEdit(edit.fileId) }
            externalBusy = ""
            loadExternalEdits()
            controller.refreshWorkspaceCounts()
            result.onSuccess {
                controller.showTransient("Edit saved on this phone")
                controller.syncNow(announce = false)
            }.onFailure { error ->
                controller.setNotice(
                    "Edited copy was not sent",
                    error.message ?: "The editing copy remains preserved on this phone.",
                    Tone.DANGER,
                )
            }
        }
    }

    fun discardExternalEdit(edit: ExternalEditEntity) {
        externalDiscardTarget = null
        scope.launch {
            externalBusy = edit.name
            val removed = withContext(Dispatchers.IO) { repo.discardExternalEdit(edit.fileId) }
            externalBusy = ""
            loadExternalEdits()
            controller.setNotice(
                if (removed) "Editing copy discarded" else "Editing copy already gone",
                if (removed) {
                    "Only the separate copy on this phone was removed. The original PC file was not changed."
                } else {
                    "There was no editing session left to discard."
                },
                if (removed) Tone.INFO else Tone.WARNING,
            )
        }
    }

    fun restoreMissing(entry: EntryDto) {
        val fileId = entry.fileId
        if (fileId == null) {
            controller.setNotice(
                "No restorable copy is linked",
                "${entry.name} is missing, but the PC does not have an indexed version record for it. Nothing was changed.",
                Tone.WARNING,
            )
            return
        }
        if (restoringMissing.contains(fileId)) return
        if (roots.firstOrNull { it.rootId == rootId }?.canEdit != true) {
            controller.setNotice(
                "This share is view only",
                "${entry.name} cannot be restored from this phone because the PC does not allow changes here.",
                Tone.WARNING,
            )
            return
        }
        restoringMissing = restoringMissing + fileId
        scope.launch {
            val history = withContext(Dispatchers.IO) { repo.versions(fileId) }
            history.onSuccess { historyResponse ->
                val latest = historyResponse.versions.firstOrNull()
                if (latest == null) {
                    val limit = if (historyResponse.snapshotMaxBytes > 0) {
                        StoragePolicy.formatBytes(historyResponse.snapshotMaxBytes)
                    } else {
                        "the PC's snapshot limit"
                    }
                    controller.setNotice(
                        "No restorable copy",
                        "${entry.name} has no verified copy in version history. The PC keeps ordinary edit snapshots only for files up to $limit. Nothing was changed.",
                        Tone.WARNING,
                    )
                } else {
                    val opId = restoreOpIds[latest.versionId] ?: UUID.randomUUID().toString().also {
                        restoreOpIds = restoreOpIds + (latest.versionId to it)
                    }
                    val result = withContext(Dispatchers.IO) {
                        repo.restoreVersion(fileId, latest.versionId, opId)
                    }
                    result.onSuccess { outcome ->
                        when (outcome.status) {
                            "APPLIED" -> {
                                restoreOpIds = restoreOpIds - latest.versionId
                                controller.setNotice(
                                    "File recovered",
                                    "${entry.name} was restored from revision ${latest.rev} and is now revision ${outcome.newRev} on the PC.",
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
                            HostFailure.from(it).detail,
                            Tone.DANGER,
                        )
                    }
                }
            }.onFailure {
                controller.setNotice(
                    "Version history unavailable",
                    HostFailure.from(it).detail,
                    Tone.DANGER,
                )
            }
            restoringMissing = restoringMissing - fileId
            loadDir(rootId ?: "", path.joinToString("/"))
            loadOffline()
        }
    }

    fun open(entry: EntryDto, ownerRootId: String = rootId ?: "", imageSequenceEntries: List<EntryDto> = emptyList()) {
        if (entry.missing) {
            restoreMissing(entry)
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
            if (Capabilities.canViewInApp(capability)) {
                if (capability == "image") {
                    // Viewing a photo must not require downloading the original
                    // merely to look at it. The viewer first uses a verified local
                    // original when one exists, otherwise a revision-scoped derived
                    // PC preview; explicit external opening still downloads bytes.
                    val source = imageSequenceEntries.ifEmpty { listOf(entry) }
                    val sequence = source.mapNotNull { candidate ->
                        val candidateId = candidate.fileId ?: return@mapNotNull null
                        if (candidate.isDir || candidate.missing || Capabilities.resolve(candidate.capability, candidate.name) != "image") {
                            return@mapNotNull null
                        }
                        ViewerSequenceItem(
                            fileId = candidateId,
                            name = candidate.name,
                            rootId = ownerRootId,
                            relPath = candidate.relPath,
                            capability = "image",
                            mime = candidate.mime,
                            size = candidate.size,
                            rev = candidate.rev,
                        )
                    }
                    controller.openViewer(
                        ViewerTarget(
                            fileId = entry.fileId ?: return,
                            name = entry.name,
                            rootId = ownerRootId,
                            relPath = entry.relPath,
                            capability = capability,
                            mime = entry.mime,
                            size = entry.size,
                            rev = entry.rev,
                            imageSequence = sequence,
                            imageSequenceIndex = sequence.indexOfFirst { it.fileId == entry.fileId },
                        ),
                    )
                } else if (capability == "pdf" || capability == "video" || capability == "audio") {
                    // PDFs and media open immediately: the viewer reads the PC's
                    // extracted text or streams playback while any needed bytes
                    // arrive. Waiting for a whole download first made a large
                    // document or video unusable for its entire transfer.
                    controller.openViewer(
                        ViewerTarget(
                            fileId = entry.fileId ?: return,
                            name = entry.name,
                            rootId = ownerRootId,
                            relPath = entry.relPath,
                            capability = capability,
                            mime = entry.mime,
                            size = entry.size,
                            rev = entry.rev,
                        ),
                    )
                } else {
                    scope.launch {
                        val cached = ensureLocal(entry, ownerRootId) ?: return@launch
                        controller.openViewer(
                            ViewerTarget(
                                fileId = cached.fileId,
                                name = entry.name,
                                rootId = ownerRootId,
                                relPath = entry.relPath,
                                capability = capability,
                                mime = entry.mime,
                                size = entry.size,
                                rev = entry.rev,
                            ),
                        )
                    }
                }
            } else if (entry.name.endsWith(".zip", ignoreCase = true)) {
                // A zip is a container, not a document: the viewer lists what
                // the archive records — from the verified local copy when one
                // exists, or straight from the PC's directory read without
                // downloading the archive just to look inside it.
                val fileId = entry.fileId
                if (fileId == null) {
                    openExternally(entry, ownerRootId)
                    return
                }
                controller.openViewer(
                    ViewerTarget(
                        fileId = fileId,
                        name = entry.name,
                        rootId = ownerRootId,
                        relPath = entry.relPath,
                        capability = capability,
                        mime = entry.mime,
                        size = entry.size,
                        rev = entry.rev,
                    ),
                )
            } else if (Capabilities.canTextPreview(entry.name, entry.size)) {
                // docx/xlsx/pptx: read in-app from the PC's already-extracted
                // search text — no original download needed just to look inside.
                val fileId = entry.fileId
                if (fileId == null) {
                    openExternally(entry, ownerRootId)
                    return
                }
                controller.openViewer(
                    ViewerTarget(
                        fileId = fileId,
                        name = entry.name,
                        rootId = ownerRootId,
                        relPath = entry.relPath,
                        capability = capability,
                        mime = entry.mime,
                        size = entry.size,
                        rev = entry.rev,
                    ),
                )
            } else {
                val ownerCanEdit = roots.firstOrNull { it.rootId == ownerRootId }?.canEdit == true
                scope.launch {
                    // Extensions are hints, not truth. A small unknown file gets one
                    // verified local read; if every byte is strict UTF-8 text it opens
                    // in the native editor. Anything else remains an opaque binary and
                    // uses the external-edit path without lossy conversion.
                    var textCache: CacheEntry? = null
                    if (entry.size <= Capabilities.MAX_EDITABLE_BYTES) {
                        val cached = ensureLocal(entry, ownerRootId, requireLocalProof = true) ?: return@launch
                        val local = java.io.File(cached.localPath)
                        val looksText = withContext(Dispatchers.IO) {
                            if (!local.isFile || local.length() > Capabilities.MAX_EDITABLE_BYTES) {
                                false
                            } else {
                                val bytes = runCatching { local.readBytes() }.getOrNull()
                                val sha256 = bytes?.let {
                                    runCatching { CopyIntegrity.hash(java.io.ByteArrayInputStream(it)) }.getOrNull()
                                }
                                bytes != null && sha256.equals(cached.localSha256, ignoreCase = true) &&
                                    TextDetection.isUtf8Text(bytes)
                            }
                        }
                        if (looksText) textCache = cached
                    }
                    val detectedCache = textCache
                    if (detectedCache != null) {
                        controller.openEditor(
                            EditTarget(
                                fileId = detectedCache.fileId,
                                name = entry.name,
                                rootId = ownerRootId,
                                relPath = entry.relPath,
                                editable = ownerCanEdit,
                                capability = "text",
                            ),
                        )
                    } else if (ownerCanEdit && ExternalEditPolicy.canWriteBack(capability, entry.size)) {
                        beginExternalEdit(entry, ownerRootId)
                    } else {
                        openExternally(entry, ownerRootId)
                    }
                }
            }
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
        val capability = Capabilities.forName(entry.name)
        // Only editable text belongs in the editor. Everything else — media,
        // Office documents, opaque binaries — opens in the viewer, which
        // renders what it can and says honestly what it cannot; the editor
        // would render binary bytes as document text.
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
            return
        }
        controller.openEditor(
            EditTarget(
                fileId = entry.fileId,
                name = entry.name,
                rootId = entry.rootId,
                relPath = entry.relPath,
                editable = true,
                capability = capability,
            ),
        )
    }

    val currentRoot = roots.firstOrNull { it.rootId == rootId }
    // A share can be one file. That case gets its own surface below, not a
    // one-row folder with a toolbar that has nothing to filter.
    val singleFileRoot = currentRoot?.isFile == true && path.isEmpty()
    val sharedRoots = roots.filter {
        it.isFile && !it.paused && !it.missing && it.rootId != rootId
    }
    val needle = query.trim().lowercase()
    fun formatOf(entry: EntryDto) = Capabilities.resolve(entry.capability, entry.name)
    fun matchesType(entry: EntryDto): Boolean = when (typeFilter) {
        "text" -> formatOf(entry) in EntryDto.TEXT_CAPABILITIES
        "pdf" -> formatOf(entry) == "pdf"
        "image" -> formatOf(entry) == "image"
        "office" -> formatOf(entry) in setOf("word", "spreadsheet", "presentation", "rtf")
        "offline" -> entry.fileId?.let { offlinePreparedById[it] } == true
        else -> true
    }
    fun rootMatchesType(root: RootDto): Boolean = when (typeFilter) {
        "text" -> Capabilities.forName(root.name) in EntryDto.TEXT_CAPABILITIES
        "pdf" -> Capabilities.forName(root.name) == "pdf"
        "image" -> Capabilities.forName(root.name) == "image"
        "office" -> Capabilities.forName(root.name) in setOf("word", "spreadsheet", "presentation", "rtf")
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
    val shareSearchActive = searchScope == "share" && needle.isNotEmpty()
    val activeContentSearch = shareContentSearch?.takeIf {
        shareSearchActive && it.rootId == rootId && it.query == query.trim() && shareContentError == null
    }
    val shareSearch = remember(shareInventory, activeContentSearch, offlineCopyResults, query, typeFilter, states, searchScope) {
        if (!shareSearchActive) {
            null
        } else if (activeContentSearch != null) {
            val entries = activeContentSearch.results.map { it.toEntry() }.filter { matchesType(it) }
            Triple(entries, entries.size, activeContentSearch.truncated)
        } else {
            val inventory = shareInventory
            if (inventory == null) {
                val copies = offlineCopyResults
                if (copies != null) {
                    val filtered = copies.filter { matchesType(it) }
                    Triple(filtered, filtered.size, false)
                } else {
                    Triple(emptyList<EntryDto>(), 0, false)
                }
            } else {
                val candidates = inventory.files.filter { matchesType(it) }
                val documents = candidates.map {
                    ShareSearch.Document(
                        name = it.name,
                        relPath = it.relPath,
                        size = it.size,
                        mtime = it.mtime,
                    )
                }
                val result = ShareSearch.search(documents, query)
                val byPath = candidates.associateBy { it.relPath }
                Triple(
                    result.documents.mapNotNull { byPath[it.relPath] },
                    result.totalMatches,
                    result.capped,
                )
            }
        }
    }

    // Recompute only when the folder, search, type or order changes; a progress
    // tick or a state refresh must not re-sort 1,000 rows on every frame.
    val visibleEntries = remember(entries, query, typeFilter, sort, shareSearchActive, shareSearch, listingComplete) {
        if (shareSearchActive) {
            shareSearch?.first ?: emptyList()
        } else {
            val filtered = entries
                .filter { needle.isEmpty() || it.name.lowercase().contains(needle) }
                .filter { it.isDir || matchesType(it) }
            if (!listingComplete) {
                // A partial page is already in the host's global name order.
                // Applying a recent/size ordering here would be briefly but
                // visibly wrong because the winning rows may not have arrived.
                filtered
            } else {
                filtered.sortedWith(
                    when (sort) {
                        "recent" -> compareBy<EntryDto> { !it.isDir }.thenByDescending { it.mtime }
                            .thenBy { it.name.lowercase() }
                        "size" -> compareBy<EntryDto> { !it.isDir }.thenByDescending { it.size }
                            .thenBy { it.name.lowercase() }
                        else -> compareBy<EntryDto> { !it.isDir }.thenBy { it.name.lowercase() }
                    },
                )
            }
        }
    }

    val visibleImageEntries = remember(visibleEntries) {
        visibleEntries.filter {
            !it.isDir && !it.missing && it.fileId != null && Capabilities.resolve(it.capability, it.name) == "image"
        }
    }

    // Missing rows are kept apart from the files that are here now.
    val missingEntries = remember(visibleEntries) { visibleEntries.filter { it.missing } }
    val presentEntries = remember(visibleEntries) { visibleEntries.filterNot { it.missing } }
    val visibleSelectablePaths = remember(presentEntries) {
        BatchOperations.selectablePaths(
            presentEntries.map {
                BatchOperations.SelectableItem(
                    relPath = it.relPath,
                    isDir = it.isDir,
                    missing = it.missing,
                    hasFileId = it.fileId != null,
                )
            },
        )
    }
    val selectionSource = remember(entries, shareInventory, activeContentSearch) {
        (entries + (shareInventory?.files ?: emptyList()) + (activeContentSearch?.results?.map { it.toEntry() } ?: emptyList()))
            .distinctBy { it.relPath }
    }
    val selectedEntries = remember(selectionSource, selectedPaths) {
        selectionSource.filter { it.relPath in selectedPaths && !it.missing && (it.isDir || it.fileId != null) }
    }

    fun removeOffline(entry: EntryDto) {
        val id = entry.fileId ?: return
        scope.launch {
            val removed = withContext(Dispatchers.IO) { repo.unpin(id) }
            detail = null
            rootId?.let { loadDir(it, path.joinToString("/")) }
            loadOffline()
            controller.setNotice(
                if (removed) "Protection removed" else "Protection still active",
                if (removed) {
                    "${entry.name} can now be cleaned up when space is needed."
                } else {
                    "Finish or discard the unsent edit before removing protection. The copy is still here."
                },
                if (removed) Tone.INFO else Tone.WARNING,
            )
        }
    }

    val hostname = controller.host?.name ?: "your PC"
    val connected = controller.connected

    fun openShareKeeping(owner: RootDto) {
        showShareSync = true
        if (shareJob != null || sharePlanning) return
        sharePlanning = true
        sharePlan = null
        scope.launch {
            val dir = path.joinToString("/")
            val result = withContext(Dispatchers.IO) {
                repo.planShare(owner.rootId, dir)
            }
            val stillCurrent = rootId == owner.rootId && path.joinToString("/") == dir
            sharePlanning = false
            if (stillCurrent) {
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

    var keepNudgeDismissed by androidx.compose.runtime.remember(currentRoot?.rootId) {
        androidx.compose.runtime.mutableStateOf(
            currentRoot?.let { controller.repo.isKeepNudgeDismissed(it.rootId) } ?: true,
        )
    }
    val showKeepSharePrompt = path.isEmpty() && currentRoot != null && !keepNudgeDismissed &&
        (shareJob == null || shareJob?.state == MirrorEngine.STATE_CANCELLED) && error == null

    Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
        val browseTrailing: @Composable () -> Unit = {
            BrowseHeaderActions(
                canCreate = currentRoot?.canEdit == true && currentRoot.isFile != true,
                onCreate = { showCreate = true },
                selectionMode = selectionMode,
                canSelect = !singleFileRoot && error == null,
                onToggleSelection = {
                    selectionMode = !selectionMode
                    if (!selectionMode) selectedPaths = emptySet()
                },
                showKeepAction = !showKeepSharePrompt,
                keepLabel = if (path.isEmpty()) "Keep this share on the phone" else "Keep this folder on the phone",
                canKeep = currentRoot != null && !sharePlanning && error == null,
                onKeepShare = { currentRoot?.let { openShareKeeping(it) } },
                syncing = controller.syncing,
                onSync = { controller.syncNow(force = true, manual = true) },
            )
        }

        val headerSubtitle = when {
            controller.syncing -> "Syncing with $hostname…"
            connected -> "From $hostname · live"
            error != null -> "PC unreachable · showing verified copies on this phone"
            else -> "Last known listing from $hostname"
        }
        if (path.isEmpty()) {
            ScreenHeader(
                eyebrow = "DocWorkspace",
                title = "Files",
                subtitle = headerSubtitle,
                trailing = browseTrailing,
            )
        } else {
            BrowsePathHeader(
                eyebrow = roots.firstOrNull { it.rootId == rootId }?.name ?: "DocWorkspace",
                title = path.last(),
                subtitle = headerSubtitle,
                onBack = {
                    val parent = path.dropLast(1)
                    path = parent
                    rootId?.let { loadDir(it, parent.joinToString("/")) }
                },
                trailing = browseTrailing,
            )
        }

        val keeping = shareJob
        // The strip is a compact proxy for the sheet, not a second truth. While
        // the sheet is open it would lag by a frame in its separate window and
        // can appear to disagree, so the detailed surface replaces it.
        val stripVisible = keeping != null && keeping.state != MirrorEngine.STATE_CANCELLED &&
            (keeping.state == MirrorEngine.STATE_RUNNING || keeping.state == MirrorEngine.STATE_QUEUED || keeping.state == MirrorEngine.STATE_PAUSED || keeping.mode == MirrorEngine.MODE_KEEP)
        if (keeping != null && stripVisible && !showShareSync) {
            MirrorStrip(job = keeping, onOpen = { showShareSync = true })
        }
        if (importBusy.isNotEmpty()) {
            ProgressLine(importBusy, null, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        if (exportBusy.isNotEmpty()) {
            ProgressLine(
                if (exportPhase == "preparing") {
                    "Preparing a verified copy of $exportBusy…"
                } else {
                    "Saving a verified copy of $exportBusy…"
                },
                null,
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        if (showKeepSharePrompt) {
            val owner = currentRoot
            if (owner != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .pressable(label = "Keep this share on the phone", onClick = { openShareKeeping(owner) })
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        DocIcon(DocIconKind.Cloud, DocColors.Accent, size = 21.dp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Keep this share on this phone",
                            style = MaterialTheme.typography.titleSmall,
                            color = DocColors.Foreground,
                        )
                        Text(
                            "Verified copies stay available without a connection.",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                        )
                    }
                    DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .size(30.dp)
                            .pressable(
                                label = "Stop suggesting",
                                onClick = {
                                    controller.repo.dismissKeepNudge(owner.rootId)
                                    keepNudgeDismissed = true
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        DocIcon(DocIconKind.Close, DocColors.Faint, size = 15.dp)
                    }
                }
                DividerLine()
            }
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

        // The folder switcher belongs to the page title, not to the filter
        // tools, so it sits directly under the header.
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

        // The toolbar survives the PC going away: folder search filters the
        // copies already here, and share search falls back to what those copies
        // can answer rather than vanishing exactly when searching matters most.
        if (!singleFileRoot) {
            BrowseToolbar(
                query = query,
                onQuery = { query = it },
                scope = searchScope,
                onScope = { searchScope = it },
                filter = typeFilter,
                onFilter = { typeFilter = it },
                sort = sort,
                onSort = { sort = it },
            )
        }

        if (selectionMode) {
            val selectAllLabel = when {
                !listingComplete -> "Select visible"
                query.isNotBlank() || typeFilter != "all" || shareSearchActive -> "Select results"
                else -> "Select all"
            }
            SelectionBar(
                count = selectedEntries.size,
                totalBytes = selectedEntries.sumOf { it.size.coerceAtLeast(0) },
                busy = changeBusy,
                canDelete = currentRoot?.canEdit == true,
                showDocumentActions = selectedEntries.none { it.isDir },
                includesFolders = selectedEntries.any { it.isDir },
                canMoveCopy = currentRoot?.canEdit == true,
                selectAllLabel = selectAllLabel,
                showSelectAll = visibleSelectablePaths.isNotEmpty() &&
                    !selectedPaths.containsAll(visibleSelectablePaths),
                onSelectAll = { selectedPaths = visibleSelectablePaths },
                onMove = { batchMoveTargets = selectedEntries },
                onCopy = { batchCopyTargets = selectedEntries },
                onKeepOffline = {
                    val candidates = selectedEntries.filter {
                        it.fileId?.let { id -> offlinePreparedById[id] } != true
                    }
                    if (candidates.isEmpty()) {
                        controller.setNotice(
                            "Already offline",
                            "The selected documents are already downloaded, verified and protected from cleanup.",
                            Tone.INFO,
                        )
                    } else {
                        batchKeepTargets = candidates
                    }
                },
                onDelete = { batchDeleteTargets = selectedEntries },
                onClear = {
                    selectedPaths = emptySet()
                    selectionMode = false
                },
            )
        }

        if (externalEdits.isNotEmpty()) {
            ExternalEditSessions(
                edits = externalEdits,
                busyName = externalBusy,
                onOpen = { openExternalEditSession(it) },
                onSend = { externalSendTarget = it },
                onDiscard = { externalDiscardTarget = it },
            )
        }

        if (path.size > 1) {
            val crumbs = path.dropLast(1)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val breadcrumbState = rememberLazyListState()
                LaunchedEffect(path) {
                    breadcrumbState.scrollToItem(crumbs.size)
                    // The nearest parent matters more than the root when horizontal
                    // space is scarce. Measure its real overflow after layout and
                    // scroll exactly far enough for the end to be visible.
                    withFrameNanos { }
                    val layout = breadcrumbState.layoutInfo
                    val nearest = layout.visibleItemsInfo.firstOrNull { it.index == crumbs.size }
                    if (nearest != null) {
                        val overflow = nearest.offset + nearest.size - layout.viewportEndOffset
                        if (overflow > 0) breadcrumbState.scrollBy(overflow.toFloat())
                    }
                }
                LazyRow(
                    Modifier.weight(1f),
                    state = breadcrumbState,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item {
                        val rootName = roots.firstOrNull { it.rootId == rootId }?.name ?: "Home"
                        Text(
                            rootName,
                            style = MaterialTheme.typography.labelMedium,
                            color = DocColors.Accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(DocRadii.sm))
                                .pressable(
                                    label = "Go to $rootName",
                                    onClick = {
                                        path = emptyList()
                                        rootId?.let { loadDir(it, "") }
                                    },
                                )
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                        )
                    }
                    itemsIndexed(crumbs) { index, segment ->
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
                                color = DocColors.Accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DocRadii.sm))
                                    .pressable(
                                        label = "Go to $segment",
                                        onClick = {
                                            val target = path.take(index + 1)
                                            path = target
                                            rootId?.let { loadDir(it, target.joinToString("/")) }
                                        },
                                    )
                                    .padding(horizontal = 4.dp, vertical = 8.dp),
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
                query = query,
                snippets = offlineSnippets,
                pendingCreates = pendingCreates,
                rootName = currentRoot?.name ?: "your PC",
                onRetry = { loadAll() },
                onRetryCreate = { controller.retrySync() },
                onRenameCreate = { op -> renameCreateTarget = op },
                onDiscardCreate = { op ->
                    scope.launch {
                        val removed = withContext(Dispatchers.IO) { repo.discardCreate(op.opId) }
                        if (removed) {
                            loadPendingCreates()
                            controller.refreshWorkspaceCounts()
                        }
                    }
                },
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

            listingComplete && visibleEntries.isEmpty() && sharedShown.isEmpty() && pendingCreates.isEmpty() -> EmptyState(
                icon = DocIconKind.Folder,
                title = if (query.isNotBlank() || typeFilter != "all") "Nothing matches" else "This folder is empty",
                body = if (query.isNotBlank() || typeFilter != "all") {
                    // Filtering runs over what is loaded; while the PC is
                    // unreachable that is the last known listing, so a miss
                    // must not read as proof that nothing exists.
                    if (!connected) {
                        "Nothing in the last known listing matches. The PC is unreachable, so anything newer cannot appear here yet."
                    } else {
                        "Clear the search or choose All to see everything the PC approved. Nothing was removed."
                    }
                } else {
                    "New documents on the PC are indexed automatically. This screen checks while it is open; pull down to check now."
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

            else -> {
                val pullState = rememberPullToRefreshState()
                if (pullState.isRefreshing) {
                    LaunchedEffect(true) {
                        val id = rootId
                        val folderJob = id?.let { loadDir(it, path.joinToString("/"), showLoading = false) }
                        val inventoryJob = if (searchScope == "share" && id != null) {
                            shareSearchRefresh += 1
                            loadShareInventory(id, force = true)
                        } else {
                            null
                        }
                        loadOffline()
                        loadPendingCreates()
                        folderJob?.join()
                        inventoryJob?.join()
                        pullState.endRefresh()
                    }
                }
                val nearListingEnd by remember {
                    derivedStateOf {
                        val layoutInfo = folderListState.layoutInfo
                        val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                        layoutInfo.totalItemsCount > 0 && lastVisible >= layoutInfo.totalItemsCount - FolderPaging.PREFETCH_REMAINING_ITEMS
                    }
                }
                LaunchedEffect(nearListingEnd, listingComplete, nextPageAfter, query, typeFilter, sort, rootId, path) {
                    val id = rootId
                    if (nearListingEnd && id != null && !listingComplete) {
                        continueListing(id, path.joinToString("/"))
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .nestedScroll(pullState.nestedScrollConnection),
                ) {
                Column(Modifier.fillMaxSize()) {
                if (!singleFileRoot) {
                    // Fixed chrome: the count and the view switch are properties
                    // of the list itself, so they stay put while the list moves.
                    // A toggle that scrolls away with the content cannot be
                    // reached in a deep folder.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (!listingComplete) {
                                val total = folderTotalCount
                                if (total != null && total > entries.size) {
                                    val shown = CountFormat.grouped(entries.size.toLong())
                                    val totalText = CountFormat.grouped(total.toLong())
                                    if (loadingMore || needsCompleteListing()) {
                                        "Loading folder · $shown of $totalText"
                                    } else {
                                        "$shown of $totalText shown"
                                    }
                                } else if (loadingMore || needsCompleteListing()) {
                                    "Loading folder…"
                                } else {
                                    "More of this folder is available"
                                }
                            } else {
                                buildString {
                                    val folders = presentEntries.count { it.isDir }
                                    val files = presentEntries.size - folders
                                    if (folders > 0) append("${CountFormat.grouped(folders.toLong())} folder${if (folders == 1) "" else "s"}")
                                    if (folders > 0 && files > 0) append(" · ")
                                    if (files > 0) append("${CountFormat.grouped(files.toLong())} document${if (files == 1) "" else "s"}")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = DocColors.Faint,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(DocRadii.sm))
                                .background(if (gridMode) DocColors.AccentSoft else androidx.compose.ui.graphics.Color.Transparent)
                                .semantics {
                                    contentDescription = if (gridMode) "Show as a list" else "Show as a grid"
                                }
                                .pressable(
                                    label = if (gridMode) "Show as a list" else "Show as a grid",
                                    onClick = {
                                        gridMode = !gridMode
                                        browseViewPrefs.edit().putBoolean("browse_grid", gridMode).apply()
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            DocIcon(
                                if (gridMode) DocIconKind.ListView else DocIconKind.GridView,
                                if (gridMode) DocColors.Accent else DocColors.Faint,
                                size = 16.dp,
                            )
                        }
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 118.dp),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    state = folderListState,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                // The workspace is the home: at its top level, the living edge
                // of the work — what you opened here, what moved on the PC —
                // surfaces where the files already are, instead of a separate
                // dashboard behind another tab.
                if (path.isEmpty()) {
                    item(key = "workspace-attention", span = { GridItemSpan(maxLineSpan) }) {
                        WorkspaceAttention(controller)
                    }
                    item(key = "workspace-recents", span = { GridItemSpan(maxLineSpan) }) {
                        WorkspaceRecents(controller)
                    }
                }
                if (pendingCreates.isNotEmpty()) {
                    item(key = "pending-header", span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp)) {
                            SectionLabel("Being created")
                            Text(
                                "Saved here first. Each row becomes a file on the PC once it confirms.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Faint,
                                modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
                            )
                        }
                    }
                    items(pendingCreates, key = { "pending-${it.opId}" }, span = { GridItemSpan(maxLineSpan) }) { op ->
                        PendingCreateRow(
                            op = op,
                            destination = com.docworkspace.app.core.PendingCreate.destination(
                                rootNamesById = roots.associate { it.rootId to it.name },
                                rootId = op.rootId,
                                dirPath = op.dirPath,
                                fileName = op.fileName,
                            ),
                            onRetry = { controller.retrySync() },
                            onRename = { renameCreateTarget = op },
                            onDiscard = {
                                scope.launch {
                                    val removed = withContext(Dispatchers.IO) { repo.discardCreate(op.opId) }
                                    if (removed) {
                                        loadPendingCreates()
                                        controller.refreshWorkspaceCounts()
                                    }
                                }
                            },
                        )
                        DividerLine(insetStart = 44)
                    }
                }
                if (shareSearchActive) {
                    item(key = "share-search-status", span = { GridItemSpan(maxLineSpan) }) {
                        ShareSearchStatus(
                            loading = shareContentLoading || (activeContentSearch == null && shareContentError == null && (shareInventoryLoading || (shareInventory == null && shareInventoryError == null))),
                            error = if (activeContentSearch == null) shareInventoryError else null,
                            copiesAnswered = offlineCopyResults != null,
                            contentError = shareContentError,
                            contentSearch = activeContentSearch != null,
                            contentIndexIncomplete = activeContentSearch?.indexComplete == false,
                            indexedFiles = activeContentSearch?.indexedFiles ?: 0,
                            unreadableFiles = activeContentSearch?.unreadableFiles ?: 0,
                            eligibleFiles = activeContentSearch?.eligibleFiles ?: 0,
                            inventoryTruncated = activeContentSearch == null && shareInventory?.truncated == true,
                            matches = shareSearch?.second ?: 0,
                            shown = presentEntries.size,
                            capped = shareSearch?.third == true,
                            onRetry = {
                                shareSearchRefresh += 1
                                rootId?.let { loadShareInventory(it, force = true) }
                            },
                        )
                    }
                }
                if (singleFileRoot) {
                    val owner = currentRoot
                    val only = visibleEntries.firstOrNull()
                    if (owner != null) {
                        item(key = "single-file", span = { GridItemSpan(maxLineSpan) }) {
                            SingleFileShare(
                                root = owner,
                                entry = only,
                                state = only?.fileId?.let { states[it] },
                                offlinePrepared = only?.fileId?.let { offlinePreparedById[it] } == true,
                                canEditExternally = only?.let { entry ->
                                    owner.canEdit && entry.fileId != null &&
                                        ExternalEditPolicy.canWriteBack(Capabilities.resolve(entry.capability, entry.name), entry.size)
                                } == true,
                                externalEditActive = only?.fileId?.let { id -> externalEdits.any { it.fileId == id } } == true,
                                externalBusy = externalBusy.isNotEmpty(),
                                onOpen = { only?.let { open(it) } },
                                onKeep = { only?.let { pendingKeep = it } },
                                onRemove = { only?.let { removeOffline(it) } },
                                onEditExternally = { only?.let { beginExternalEdit(it, owner.rootId) } },
                                onReturnExternalEdit = {
                                    only?.fileId?.let { id -> externalEdits.firstOrNull { it.fileId == id } }
                                        ?.let { openExternalEditSession(it) }
                                },
                            )
                        }
                    }
                } else items(
                    presentEntries,
                    // The mode is part of the key: an item whose span mutates
                    // in place can be misplaced or dropped by the lazy grid
                    // (rows vanished after a grid/list round trip on device).
                    // A tile and a row are different visual entities; keys
                    // that say so force honest recomposition on a switch.
                    key = { (if (gridMode) "g:" else "l:") + it.relPath + it.name },
                    span = { if (gridMode) GridItemSpan(1) else GridItemSpan(maxLineSpan) },
                ) { entry ->
                    val fileId = entry.fileId
                    val state = fileId?.let { states[it] }
                    val downloadFraction = fileId?.let { progress[it] }
                    val uploadFraction = fileId?.let { replacementUploadProgress[it] }
                    val fraction = downloadFraction ?: uploadFraction
                    val openEntry: () -> Unit = {
                        if (selectionMode && !entry.missing) {
                            toggleSelection(entry)
                        } else if (entry.isDir) {
                            // A row tap is a decision to browse that folder. Keeping
                            // the old folder's query active would hide its contents
                            // behind a filter the person cannot see anymore.
                            query = ""
                            typeFilter = "all"
                            path = path + entry.name
                            rootId?.let { loadDir(it, path.joinToString("/")) }
                        } else {
                            open(entry, imageSequenceEntries = visibleImageEntries)
                        }
                    }
                    if (gridMode) {
                        BrowseCard(
                            entry = entry,
                            repo = repo,
                            state = state,
                            offlinePrepared = fileId?.let { offlinePreparedById[it] } == true,
                            selected = entry.relPath in selectedPaths,
                            selectionMode = selectionMode,
                            onClick = openEntry,
                            onDetails = { openDetails(entry) },
                            onToggleSelect = if (entry.missing) null else {
                                { toggleSelection(entry) }
                            },
                        )
                    } else {
                        BrowseRow(
                            entry = entry,
                            repo = repo,
                            state = state,
                            offlinePrepared = fileId?.let { offlinePreparedById[it] } == true,
                            fraction = fraction,
                            fractionIsUpload = downloadFraction == null && uploadFraction != null,
                            restoring = fileId != null && restoringMissing.contains(fileId),
                            location = if (shareSearchActive) entry.relPath else null,
                            selected = entry.relPath in selectedPaths,
                            selectionMode = selectionMode,
                            onToggleSelect = { toggleSelection(entry) },
                            onClick = openEntry,
                            onKeep = { pendingKeep = entry },
                            onDetails = { openDetails(entry) },
                        )
                        DividerLine(insetStart = if (selectionMode) 98 else 66)
                    }
                }
                if (missingEntries.isNotEmpty()) {
                    // One compact notice instead of a paragraph. It is a fact
                    // about the PC, not a row, so it sits in its own tinted box
                    // and the count stays the loudest thing in it.
                    item(key = "missing-summary", span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .clip(RoundedCornerShape(DocRadii.md))
                                .background(DocColors.Subtle)
                                .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DocIcon(DocIconKind.Alert, DocColors.Faint, size = 15.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (missingEntries.size == 1) "1 document is missing on the PC"
                                    else "${missingEntries.size} documents are missing on the PC",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = DocColors.Muted,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "Moved or deleted on the PC. Open a missing document to restore it when a copy exists.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DocColors.Faint,
                                )
                            }
                            Text(
                                if (showMissing) "Hide" else "Show",
                                style = MaterialTheme.typography.labelLarge,
                                color = DocColors.Accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DocRadii.sm))
                                    .pressable(label = if (showMissing) "Hide missing documents" else "Show missing documents") {
                                        showMissing = !showMissing
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                    if (showMissing) {
                        items(missingEntries, key = { "missing-" + it.relPath + it.name }, span = { GridItemSpan(maxLineSpan) }) { entry ->
                            BrowseRow(
                                entry = entry,
                                repo = repo,
                                state = entry.fileId?.let { states[it] },
                                offlinePrepared = entry.fileId?.let { offlinePreparedById[it] } == true,
                                fraction = null,
                                restoring = entry.fileId != null && restoringMissing.contains(entry.fileId),
                                location = if (shareSearchActive) entry.relPath else null,
                                onClick = { open(entry) },
                                onKeep = { pendingKeep = entry },
                                onDetails = { openDetails(entry) },
                            )
                            DividerLine(insetStart = if (selectionMode) 98 else 66)
                        }
                    }
                }
                if (!listingComplete && entries.isNotEmpty()) {
                    item(key = "listing-progress", span = { GridItemSpan(maxLineSpan) }) {
                        val pageFailure = continuationError
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (pageFailure != null) {
                                Text(
                                    "The rest of this folder could not load.",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = DocColors.Warning,
                                )
                                Text(
                                    pageFailure.detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DocColors.Faint,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                QuietButton("Try again") {
                                    continuationError = null
                                    rootId?.let { continueListing(it, path.joinToString("/")) }
                                }
                            } else {
                                Text(
                                    if (loadingMore || needsCompleteListing()) {
                                        "Loading more of this folder…"
                                    } else {
                                        "More rows load as you reach them"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DocColors.Faint,
                                )
                            }
                        }
                    }
                }
                item(key = "footer", span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(12.dp)) }
                }
                }
                if (pullState.isRefreshing || pullState.progress > 0f) {
                    PullToRefreshContainer(
                        state = pullState,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
                }
            }
        }
        }

        if (wide) {
            Box(Modifier.width(1.dp).fillMaxHeight().background(DocColors.Border))
            DetailsPane(
                entry = detail,
                cached = detailCached,
                state = detailState,
                versions = detailVersions,
                snapshotMaxBytes = detailSnapshotMaxBytes,
                versionsError = detailVersionsError,
                folderStats = detailFolderStats,
                folderStatsLoading = detailFolderStatsLoading,
                folderStatsError = detailFolderStatsError,
                versionPreview = versionPreview,
                versionPreviewFor = versionPreviewFor,
                versionMessage = versionMessage,
                versionBusy = versionBusy,
                canWrite = currentRoot?.canEdit == true,
                canEditExternally = detail?.let { entry ->
                    currentRoot?.canEdit == true && !entry.missing && !entry.isDir &&
                        entry.fileId != null &&
                        ExternalEditPolicy.canWriteBack(Capabilities.resolve(entry.capability, entry.name), entry.size)
                } == true,
                externalEditActive = detail?.fileId?.let { id -> externalEdits.any { it.fileId == id } } == true,
                onClose = { detail = null },
                onOpen = {
                    detail = null
                    open(it, imageSequenceEntries = visibleImageEntries)
                },
                onEditExternally = {
                    val owner = rootId ?: ""
                    detail = null
                    beginExternalEdit(it, owner)
                },
                onReturnExternalEdit = {
                    val active = detail?.fileId?.let { id -> externalEdits.firstOrNull { it.fileId == id } }
                    detail = null
                    active?.let { openExternalEditSession(it) }
                },
                onKeep = { pendingKeep = it },
                onRemoveOffline = { removeOffline(it) },
                onPreviewVersion = { toggleVersionPreview(it) },
                onRestoreVersion = { beginRestore(it) },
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
                        loadStates(entries)
                        val result = report
                        val scopeName = if (dir.isBlank()) "share" else "folder"
                        val title = when {
                            result == null -> "Offline copy not finished"
                            result.state == MirrorEngine.STATE_QUEUED -> "Waiting for your PC"
                            result.state == MirrorEngine.STATE_PAUSED -> "Paused, nothing lost"
                            result.failed > 0 -> "Copied, with a few gaps"
                            mode == MirrorEngine.MODE_KEEP -> "This $scopeName stays in step"
                            else -> "This $scopeName is on your phone"
                        }
                        val body = result?.message ?: "Your PC did not answer. Nothing was downloaded."
                        val attention = result == null || result.failed > 0 || result.state == MirrorEngine.STATE_PAUSED || result.state == MirrorEngine.STATE_QUEUED
                        if (attention) {
                            controller.setNotice(title, body, Tone.WARNING)
                        } else {
                            // A completed copy is routine success, not a decision,
                            // so it must not demand an OK tap before the person
                            // can use the files they just downloaded.
                            controller.showTransient(body, Tone.SUCCESS)
                        }
                    }
                }
            },
            onPause = {
                val id = rootId
                if (id != null) {
                    scope.launch {
                        withContext(Dispatchers.IO) { repo.pauseShare(id, path.joinToString("/")) }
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
                                val existing = repo.mirrorJob(id, dir)
                                if (existing == null || existing.state == MirrorEngine.STATE_CANCELLED) {
                                    repo.syncShare(id, owner?.name ?: "share", dir, MirrorEngine.MODE_ONCE)
                                } else {
                                    repo.resumeShare(id, dir)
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
                        loadStates(entries)
                    }
                }
            },
            onStop = {
                val id = rootId
                if (id != null) {
                    scope.launch {
                        withContext(Dispatchers.IO) { repo.cancelShare(id, path.joinToString("/")) }
                        loadShareJob()
                    }
                }
            },
            onForget = {
                val id = rootId
                if (id != null) {
                    scope.launch {
                        withContext(Dispatchers.IO) { repo.forgetShare(id, path.joinToString("/")) }
                        shareJob = null
                        sharePlan = null
                    }
                }
            },
        )
    }

    val renamingCreate = renameCreateTarget
    if (renamingCreate != null) {
        RenameCreateDialog(
            op = renamingCreate,
            onDismiss = { renameCreateTarget = null },
            onRename = { newName ->
                renameCreateTarget = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        repo.renameFailedCreate(renamingCreate.opId, newName)
                    }
                    loadPendingCreates()
                    controller.refreshWorkspaceCounts()
                    if (result.renamed) {
                        controller.setNotice(
                            "Creation renamed",
                            "“$newName” is queued as a fresh operation. Nothing is claimed as created until the PC confirms.",
                            Tone.INFO,
                        )
                        controller.syncNow(announce = false)
                    } else {
                        controller.setNotice(
                            "Name was not changed",
                            result.reason ?: "The creation could not be renamed safely.",
                            Tone.WARNING,
                        )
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
            existingNames = (entries.map { it.name } + pendingCreates.map { it.fileName }).toSet(),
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
                        controller.showTransient(if (isFolder) "Folder saved on this phone" else "File saved on this phone")
                        controller.syncNow(announce = false)
                    }
                }
            },
            onImport = {
                showCreate = false
                importLauncher.launch(arrayOf("*/*"))
            },
        )
    }

    val sendingExternal = externalSendTarget
    if (sendingExternal != null) {
        ConfirmDialog(
            title = "Send edited copy to Windows?",
            body = buildString {
                append(sendingExternal.name)
                append(" · ")
                append(StoragePolicy.formatBytes(sendingExternal.lastSize))
                append("\n\nMake sure the other app has finished saving. DocWorkspace freezes these bytes exactly as they are now and sends them as an edit based on revision ")
                append(sendingExternal.baseRev)
                append(". If the PC file changed in the meantime, neither version is overwritten silently: the conflict is kept for a decision.")
            },
            confirmLabel = "Send to Windows",
            onConfirm = { sendExternalEdit(sendingExternal) },
            onDismiss = { externalSendTarget = null },
        )
    }

    val discardingExternal = externalDiscardTarget
    if (discardingExternal != null) {
        val changed = discardingExternal.state == ExternalEditPolicy.STATE_CHANGED
        val missing = discardingExternal.state == ExternalEditPolicy.STATE_MISSING
        ConfirmDialog(
            title = if (changed) "Discard the edited copy?" else "Discard the editing copy?",
            body = buildString {
                append(discardingExternal.name)
                append("\n\nThe original PC file is not changed. ")
                when {
                    changed -> append("The separate copy on this phone has changes that are not on the PC. Discarding permanently removes those edited bytes from DocWorkspace.")
                    missing -> append("The staging copy is already missing. This removes only the editing-session record.")
                    else -> append("The copy has no changes, so nothing written in another app is lost.")
                }
            },
            confirmLabel = "Discard copy",
            destructive = changed || missing,
            onConfirm = { discardExternalEdit(discardingExternal) },
            onDismiss = { externalDiscardTarget = null },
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

    val keepBatch = batchKeepTargets
    if (keepBatch != null) {
        val bytes = keepBatch.sumOf { it.size.coerceAtLeast(0) }
        ConfirmDialog(
            title = "Keep ${keepBatch.size} documents offline?",
            body = buildString {
                append(StoragePolicy.formatBytes(bytes))
                append(" will be downloaded, checked byte-for-byte against the PC, and stay protected from cleanup. When an earlier copy is already here, only the changed parts cross the network.")
                if (keepBatch.size > 1) {
                    append("\n\n")
                    append(keepBatch.take(4).joinToString("\n") { it.name })
                    if (keepBatch.size > 4) append("\nand ${keepBatch.size - 4} more")
                }
            },
            confirmLabel = "Keep offline",
            onConfirm = { keepSelectedOffline(keepBatch) },
            onDismiss = { batchKeepTargets = null },
        )
    }

    val deleteBatch = batchDeleteTargets
    if (deleteBatch != null) {
        ConfirmDialog(
            title = "Delete ${deleteBatch.size} ${BatchOperations.selectionNoun(deleteBatch.count { !it.isDir }, deleteBatch.count { it.isDir })} on the PC?",
            body = buildString {
                append("These items are removed from their Windows folder one at a time. Files with saved versions remain restorable from history. Folders are moved into recovery first, including everything inside them.")
                append("\n\n")
                append(deleteBatch.take(4).joinToString("\n") { it.name })
                if (deleteBatch.size > 4) append("\nand ${deleteBatch.size - 4} more")
                val unsynced = deleteBatch.count { entry ->
                    hasUnreconciledLocalWork(entry.fileId?.let { states[it] })
                }
                if (unsynced > 0) {
                    append("\n\n$unsynced selected document")
                    if (unsynced != 1) append("s")
                    append(" have unsynced phone changes. Those changes stay on this phone, but deleting the PC original may turn them into conflict decisions.")
                }
            },
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = { deleteSelected(deleteBatch) },
            onDismiss = { batchDeleteTargets = null },
        )
    }

    val moveBatch = batchMoveTargets
    if (moveBatch != null) {
        val moveNoun = BatchOperations.selectionNoun(moveBatch.count { !it.isDir }, moveBatch.count { it.isDir })
        DestinationPickerDialog(
            title = "Move ${moveBatch.size} $moveNoun on the PC",
            rootId = rootId ?: "",
            repo = repo,
            initialPath = path.joinToString("/"),
            helper = "Open a folder to choose where the items go. Each item keeps its name.",
            confirmLabel = "Move here",
            blockedPaths = moveBatch.filter { it.isDir }.map { it.relPath }.toSet(),
            blockedHelp = if (moveBatch.any { it.isDir }) "Selected folders and their contents are not available as destinations." else null,
            onDismiss = { batchMoveTargets = null },
            onConfirm = { value -> moveSelected(moveBatch, value) },
        )
    }

    val copyBatch = batchCopyTargets
    if (copyBatch != null) {
        val copyNoun = BatchOperations.selectionNoun(copyBatch.count { !it.isDir }, copyBatch.count { it.isDir })
        DestinationPickerDialog(
            title = "Copy ${copyBatch.size} $copyNoun on the PC",
            rootId = rootId ?: "",
            repo = repo,
            initialPath = path.joinToString("/"),
            helper = "The PC copies the bytes directly. In the same folder, copies get “copy” in their names; in another folder they keep their names. Existing items are never replaced.",
            confirmLabel = "Copy here",
            blockedPaths = copyBatch.filter { it.isDir }.map { it.relPath }.toSet(),
            blockedHelp = if (copyBatch.any { it.isDir }) "Selected folders and their contents are not available as destinations." else null,
            onDismiss = { batchCopyTargets = null },
            onConfirm = { value -> copySelected(copyBatch, value) },
        )
    }

    val restoring = restoreTarget
    if (restoring != null) {
        val current = detail
        ConfirmDialog(
            title = "Restore revision ${restoring.rev}?",
            body = buildString {
                append(current?.name ?: "This document")
                append(" will return to the selected version on the PC. ")
                append("The PC first keeps the version it replaces in history, so this restore can be undone.")
                if (detailState == DocState.WAITING_TO_SYNC || detailState == DocState.SAVED_LOCALLY) {
                    append("\n\nThis phone has unsynced changes. They are not deleted; if the PC moved on, they will need a conflict decision.")
                }
            },
            confirmLabel = "Restore",
            onConfirm = { restoreVersion(restoring) },
            onDismiss = { restoreTarget = null },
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
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 30.dp),
            ) {
                Text(
                    shown.name,
                    style = MaterialTheme.typography.headlineSmall,
                    color = DocColors.Foreground,
                )
                Spacer(Modifier.height(3.dp))
                if (shown.relPath.isNotBlank() && shown.relPath != shown.name) {
                    Text(
                        shown.relPath,
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
                Spacer(Modifier.height(18.dp))
                PrimaryButton(if (shown.missing) "Restore" else "Open", Modifier.fillMaxWidth()) {
                    detail = null
                    open(shown, imageSequenceEntries = visibleImageEntries)
                }
                Spacer(Modifier.height(8.dp))
                if (pinned) {
                    DetailActionRow(
                        icon = DocIconKind.Cloud,
                        text = "Remove offline copy",
                    ) {
                        val id = shown.fileId ?: return@DetailActionRow
                        detail = null
                        scope.launch {
                            val removed = withContext(Dispatchers.IO) { repo.unpin(id) }
                            loadDir(rootId ?: "", path.joinToString("/"))
                            loadOffline()
                            controller.setNotice(
                                if (removed) "Protection removed" else "Protection still active",
                                if (removed) {
                                    "${shown.name} can now be cleaned up when space is needed."
                                } else {
                                    "Finish or discard the unsent edit before removing protection. The copy is still here."
                                },
                                if (removed) Tone.INFO else Tone.WARNING,
                            )
                        }
                    }
                } else if (shown.fileId != null) {
                    DetailActionRow(
                        icon = DocIconKind.Cloud,
                        text = "Keep offline",
                    ) {
                        detail = null
                        pendingKeep = shown
                    }
                }
                val shownFormat = Capabilities.resolve(shown.capability, shown.name)
                val activeExternalEdit = shown.fileId?.let { id -> externalEdits.firstOrNull { it.fileId == id } }
                val canEditExternally = currentRoot?.canEdit == true && !shown.missing && !shown.isDir &&
                    shown.fileId != null && ExternalEditPolicy.canWriteBack(shownFormat, shown.size)
                if (activeExternalEdit != null || canEditExternally) {
                    DetailActionRow(
                        icon = DocIconKind.Pen,
                        text = if (activeExternalEdit != null) "Return to external editing" else "Edit in another app",
                        enabled = externalBusy.isEmpty(),
                    ) {
                        val active = activeExternalEdit
                        detail = null
                        if (active != null) {
                            openExternalEditSession(active)
                        } else {
                            beginExternalEdit(shown, rootId ?: "")
                        }
                    }
                }
                if (!shown.missing && !shown.isDir && shown.fileId != null) {
                    DetailActionRow(
                        icon = DocIconKind.Download,
                        text = if (detailHasDraft) "Save unsent copy" else "Save a copy",
                        enabled = exportBusy.isEmpty(),
                    ) {
                        detail = null
                        beginSaveCopy(shown)
                    }
                }
                if (currentRoot?.canEdit == true && !shown.missing) {
                    Spacer(Modifier.height(8.dp))
                    DividerLine()
                    Spacer(Modifier.height(4.dp))
                    DetailActionRow(
                        icon = DocIconKind.Pen,
                        text = "Rename",
                        enabled = changeBusy.isEmpty(),
                    ) {
                        detail = null
                        renaming = shown
                    }
                    DetailActionRow(
                        icon = DocIconKind.Copy,
                        text = "Copy",
                        enabled = changeBusy.isEmpty(),
                    ) {
                        detail = null
                        copying = shown
                    }
                    DetailActionRow(
                        icon = DocIconKind.Move,
                        text = "Move",
                        enabled = changeBusy.isEmpty(),
                    ) {
                        detail = null
                        moving = shown
                    }
                    DetailActionRow(
                        icon = DocIconKind.Trash,
                        text = "Delete",
                        enabled = changeBusy.isEmpty(),
                        destructive = true,
                    ) {
                        detail = null
                        deleting = shown
                    }
                    if (changeBusy.isNotEmpty()) {
                        Text(
                            changeBusy,
                            style = MaterialTheme.typography.labelMedium,
                            color = DocColors.Accent,
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    "Details",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                )
                Spacer(Modifier.height(3.dp))
                if (shown.isDir) {
                    KeyValueRow("Kind", "Folder")
                    KeyValueRow("Workspace path", shown.relPath.ifBlank { shown.name })
                    KeyValueRow(
                        "On the PC",
                        if (shown.missing) "Missing from the folder" else "Present in this share",
                    )
                    KeyValueRow(
                        "Contents",
                        when {
                            detailFolderStatsLoading -> "Counting on the PC…"
                            detailFolderStatsError != null -> "Could not be counted"
                            detailFolderStats != null -> FolderStatsFormat.summary(detailFolderStats!!)
                            else -> "Not counted"
                        },
                    )
                    detailFolderStatsError?.let {
                        KeyValueRow("Counting problem", it)
                    }
                } else {
                    KeyValueRow("Size", StoragePolicy.formatBytes(shown.size))
                    KeyValueRow("Workspace path", shown.relPath.ifBlank { shown.name })
                    KeyValueRow("Modified", versionTime(shown.mtime))
                    KeyValueRow(
                        "On the PC",
                        when {
                            shown.missing -> "Missing from the folder"
                            shown.rev > 0 -> "Revision ${shown.rev}"
                            else -> "Not indexed yet"
                        },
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
                    KeyValueRow("Format", "${Capabilities.label(format)} · ${Capabilities.actionLabel(format, shown.name, shown.size)}")
                }
                KeyValueRow("Access", if (currentRoot?.canEdit == true) "View and edit" else "View only")
                if (!shown.isDir && shown.fileId != null) {
                    VersionHistorySection(
                        historyKey = shown.fileId ?: shown.relPath,
                        versions = detailVersions,
                        snapshotMaxBytes = detailSnapshotMaxBytes,
                        currentSize = shown.size,
                        loadError = detailVersionsError,
                        preview = versionPreview,
                        previewFor = versionPreviewFor,
                        message = versionMessage,
                        busy = versionBusy,
                        canWrite = currentRoot?.canEdit == true,
                        canPreview = Capabilities.canPreviewVersion(Capabilities.resolve(shown.capability, shown.name), shown.name),
                        monospacePreview = Capabilities.resolve(shown.capability, shown.name) in setOf("json", "xml"),
                        onPreview = { toggleVersionPreview(it) },
                        onRestore = { beginRestore(it) },
                    )
                }
            }
        }
    }

    val renameTarget = renaming
    if (renameTarget != null) {
        TextEntryDialog(
            title = "Rename on the PC",
            label = "New name",
            initial = renameTarget.name,
            helper = "The file keeps its place in ${currentRoot?.name ?: "this share"}.",
            confirmLabel = "Rename",
            selectInitial = true,
            onDismiss = { renaming = null },
            onConfirm = { value ->
                renaming = null
                val root = rootId ?: return@TextEntryDialog
                val sourceDir = EntryRefresh.reloadAfterRenameOrMove(path.joinToString("/"))
                scope.launch {
                    changeBusy = "Renaming on the PC…"
                    val result = withContext(Dispatchers.IO) {
                        repo.renameEntry(root, renameTarget.relPath.ifBlank { renameTarget.name }, value)
                    }
                    result.onSuccess {
                        // Reload the folder on screen; the PC's answer names
                        // the item, not the folder to show.
                        val reload = loadDir(root, sourceDir)
                        reload.invokeOnCompletion { changeBusy = "" }
                        if (searchScope == "share") loadShareInventory(root, force = true)
                        controller.showTransient("Renamed on the PC")
                    }.onFailure { error ->
                        changeBusy = ""
                        controller.setNotice(
                            "The PC did not rename it",
                            error.message ?: "Nothing changed.",
                            Tone.DANGER,
                        )
                    }
                }
            },
        )
    }

    val moveTarget = moving
    if (moveTarget != null) {
        val moveSourceDir = BatchOperations.parentDir(moveTarget.relPath, moveTarget.name)
        DestinationPickerDialog(
            title = "Move on the PC",
            rootId = rootId ?: "",
            repo = repo,
            initialPath = moveSourceDir,
            helper = "Open a folder to choose where the item goes. The item keeps its name.",
            confirmLabel = "Move here",
            blockedPaths = if (moveTarget.isDir) setOf(moveTarget.relPath) else emptySet(),
            blockedHelp = if (moveTarget.isDir) "This folder and its contents are not available as destinations." else null,
            onDismiss = { moving = null },
            onConfirm = { value ->
                moving = null
                val root = rootId ?: return@DestinationPickerDialog
                val destination = value.trim().trim('/')
                if (moveSourceDir == destination) {
                    controller.showTransient("Already in this folder", Tone.INFO)
                    return@DestinationPickerDialog
                }
                val reloadDir = EntryRefresh.reloadAfterRenameOrMove(path.joinToString("/"))
                scope.launch {
                    changeBusy = "Moving on the PC…"
                    val result = withContext(Dispatchers.IO) {
                        repo.moveEntry(root, moveTarget.relPath.ifBlank { moveTarget.name }, destination)
                    }
                    result.onSuccess {
                        // Refresh the folder the item left. Reloading the
                        // result path loaded the moved item itself as a
                        // folder, so the source listing never updated.
                        val reload = loadDir(root, reloadDir)
                        reload.invokeOnCompletion { changeBusy = "" }
                        if (searchScope == "share") loadShareInventory(root, force = true)
                        controller.showTransient("Moved on the PC")
                    }.onFailure { error ->
                        changeBusy = ""
                        controller.setNotice(
                            "The PC did not move it",
                            error.message ?: "Nothing changed.",
                            Tone.DANGER,
                        )
                    }
                }
            },
        )
    }

    val deleteTarget = deleting
    if (deleteTarget != null) {
        ConfirmDialog(
            title = "Delete on the PC?",
            body = buildString {
                append(deleteTarget.name)
                append("\n\nThis removes the item from its Windows folder. ")
                append(
                    when {
                        deleteTarget.isDir -> "The whole folder is moved into recovery first, including everything inside it. You can restore it from Review. If that recovery move cannot be made safely, the delete is refused instead."
                        else ->
                            "This file keeps a restorable copy in version history. If that copy cannot be written, the delete is refused instead."
                    },
                )
                if (hasUnreconciledLocalWork(deleteTarget.fileId?.let { states[it] })) {
                    append("\n\nThis phone has changes or sync decisions for it. They are not deleted, but removing the PC original may turn them into a conflict decision.")
                }
            },
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                deleting = null
                val root = rootId ?: return@ConfirmDialog
                val sourceDir = EntryRefresh.reloadAfterDelete(path.joinToString("/"))
                val deletedRel = deleteTarget.relPath.ifBlank { deleteTarget.name }
                scope.launch {
                    changeBusy = "Deleting on the PC…"
                    val result = withContext(Dispatchers.IO) {
                        repo.deleteEntry(root, deletedRel)
                    }
                    result.onSuccess {
                        // Gone from the list now, not after a manual sync.
                        // The reload right behind it confirms the PC's view.
                        val keep = EntryRefresh.visibleAfterDelete(entries.map { it.relPath }, deletedRel).toSet()
                        entries = entries.filter { it.relPath in keep }
                        val reload = loadDir(root, sourceDir)
                        reload.invokeOnCompletion { changeBusy = "" }
                        if (searchScope == "share") loadShareInventory(root, force = true)
                        controller.showTransient("Deleted on the PC")
                    }.onFailure { error ->
                        changeBusy = ""
                        controller.setNotice(
                            "The PC did not delete it",
                            error.message ?: "Nothing changed.",
                            Tone.DANGER,
                        )
                    }
                }
            },
            onDismiss = { deleting = null },
        )
    }

    val copyTarget = copying
    if (copyTarget != null) {
        val sourceDir = BatchOperations.parentDir(copyTarget.relPath, copyTarget.name)
        DestinationPickerDialog(
            title = "Copy on the PC",
            rootId = rootId ?: "",
            repo = repo,
            initialPath = sourceDir,
            helper = "Open a folder to choose where the copy goes. In the same folder, the copy gets a new name.",
            confirmLabel = "Copy here",
            blockedPaths = if (copyTarget.isDir) setOf(copyTarget.relPath) else emptySet(),
            blockedHelp = if (copyTarget.isDir) "This folder and its contents are not available as destinations." else null,
            onDismiss = { copying = null },
            onConfirm = { value ->
                copying = null
                val root = rootId ?: return@DestinationPickerDialog
                val destination = value.trim().trim('/')
                val targetName = BatchOperations.copyName(
                    copyTarget.name,
                    sourceDir,
                    destination,
                    isDir = copyTarget.isDir,
                )
                scope.launch {
                    changeBusy = "Copying on the PC…"
                    val result = withContext(Dispatchers.IO) {
                        repo.copyEntry(
                            root,
                            copyTarget.relPath.ifBlank { copyTarget.name },
                            targetName,
                            destination,
                        )
                    }
                    result.onSuccess {
                        // Refresh the folder on screen. When the copy landed
                        // elsewhere this is a no-op visually, but it keeps the
                        // source listing truthful after external index changes.
                        val reload = loadDir(root, path.joinToString("/"))
                        reload.invokeOnCompletion { changeBusy = "" }
                        if (searchScope == "share") loadShareInventory(root, force = true)
                        controller.showTransient("Copied on the PC")
                    }.onFailure { error ->
                        changeBusy = ""
                        controller.setNotice(
                            "The PC did not copy it",
                            error.message ?: "Nothing changed.",
                            Tone.DANGER,
                        )
                    }
                }
            },
        )
    }
}

private fun hasUnreconciledLocalWork(state: DocState?): Boolean = state in setOf(
    DocState.SAVED_LOCALLY,
    DocState.WAITING_TO_SYNC,
    DocState.SYNCING,
    DocState.HOST_COMMITTED_PENDING_RECONCILE,
    DocState.PAUSED,
    DocState.CONFLICT,
    DocState.UNKNOWN_OUTCOME,
    DocState.RECOVERY_REQUIRED,
    DocState.ATTENTION_REQUIRED,
)

private fun fileDate(at: Long): String =
    if (at <= 0) {
        "date unknown"
    } else {
        SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(at))
    }

@Composable
private fun ExternalEditSessions(
    edits: List<ExternalEditEntity>,
    busyName: String,
    onOpen: (ExternalEditEntity) -> Unit,
    onSend: (ExternalEditEntity) -> Unit,
    onDiscard: (ExternalEditEntity) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        SectionLabel("Editing in another app")
        edits.forEachIndexed { index, edit ->
            if (index > 0) Spacer(Modifier.height(6.dp))
            val changed = edit.state == ExternalEditPolicy.STATE_CHANGED
            val missing = edit.state == ExternalEditPolicy.STATE_MISSING
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(DocRadii.md))
                    .background(if (missing) DocColors.DangerSoft else DocColors.Subtle)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DocIcon(
                        fileIcon(Capabilities.resolve("", edit.name)),
                        if (missing) DocColors.Danger else if (changed) DocColors.Warning else DocColors.Faint,
                        size = 17.dp,
                    )
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            breakingName(edit.name),
                            style = MaterialTheme.typography.labelLarge,
                            color = DocColors.Foreground,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            when {
                                missing -> "Editing copy is missing. The original PC file was not changed."
                                changed -> "Changed on this phone · ${StoragePolicy.formatBytes(edit.lastSize)} · based on revision ${edit.baseRev}"
                                else -> "No changes yet · based on revision ${edit.baseRev}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (missing) DocColors.Danger else DocColors.Muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!missing) {
                        QuietButton("Open again", enabled = busyName.isEmpty()) { onOpen(edit) }
                    }
                    if (changed) {
                        QuietButton("Send…", enabled = busyName.isEmpty()) { onSend(edit) }
                    }
                    QuietButton("Discard", enabled = busyName.isEmpty(), destructive = changed || missing) { onDiscard(edit) }
                }
            }
        }
    }
}

/** One quiet, full-width action in a file details sheet. Icon, label and a
 * real pressed state stay together instead of scattering loose text buttons. */
@Composable
private fun DetailActionRow(
    icon: DocIconKind,
    text: String,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val fg = when {
        !enabled -> DocColors.Faint
        destructive -> DocColors.Danger
        else -> DocColors.Foreground
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .pressable(enabled = enabled, label = text, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (destructive) DocColors.DangerSoft else DocColors.Subtle),
            contentAlignment = Alignment.Center,
        ) {
            DocIcon(icon, fg, size = 18.dp)
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
    versions: List<VersionDto>?,
    snapshotMaxBytes: Long,
    versionsError: String?,
    folderStats: FolderStatsDto?,
    folderStatsLoading: Boolean,
    folderStatsError: String?,
    versionPreview: VersionContentDto?,
    versionPreviewFor: String,
    versionMessage: String?,
    versionBusy: String,
    canWrite: Boolean,
    canEditExternally: Boolean,
    externalEditActive: Boolean,
    onClose: () -> Unit,
    onOpen: (EntryDto) -> Unit,
    onEditExternally: (EntryDto) -> Unit,
    onReturnExternalEdit: () -> Unit,
    onKeep: (EntryDto) -> Unit,
    onRemoveOffline: (EntryDto) -> Unit,
    onPreviewVersion: (VersionDto) -> Unit,
    onRestoreVersion: (VersionDto) -> Unit,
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
                "Choose \u22ef beside an item to see its details here while the list stays in view.",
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
        if (entry.relPath.isNotBlank() && entry.relPath != entry.name) {
            Text(
                entry.relPath,
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
        if (entry.isDir) {
            KeyValueRow("Kind", "Folder")
            KeyValueRow(
                "On the PC",
                if (entry.missing) "Missing from the folder" else "Present in this share",
            )
            KeyValueRow(
                "Contents",
                when {
                    folderStatsLoading -> "Counting on the PC…"
                    folderStatsError != null -> "Could not be counted"
                    folderStats != null -> FolderStatsFormat.summary(folderStats)
                    else -> "Not counted"
                },
            )
            folderStatsError?.let { KeyValueRow("Counting problem", it) }
        } else {
            KeyValueRow("Size", StoragePolicy.formatBytes(entry.size))
            KeyValueRow(
                "On the PC",
                when {
                    entry.missing -> "Missing from the folder"
                    entry.rev > 0 -> "Revision ${entry.rev}"
                    else -> "Not indexed yet"
                },
            )
            KeyValueRow(
                "On this phone",
                when {
                    cached == null -> "Not downloaded"
                    pinned -> "Available offline"
                    else -> "Cached copy"
                },
            )
        }
        val format = Capabilities.resolve(entry.capability, entry.name)
        if (!entry.isDir) {
            KeyValueRow("Format", "${Capabilities.label(format)} · ${Capabilities.actionLabel(format, entry.name, entry.size)}")
        }
        KeyValueRow("Access", if (canWrite) "View and edit" else "View only")
        if (!entry.isDir && entry.fileId != null) {
            VersionHistorySection(
                historyKey = entry.fileId ?: entry.relPath,
                versions = versions,
                snapshotMaxBytes = snapshotMaxBytes,
                currentSize = entry.size,
                loadError = versionsError,
                preview = versionPreview,
                previewFor = versionPreviewFor,
                message = versionMessage,
                busy = versionBusy,
                canWrite = canWrite,
                canPreview = Capabilities.canPreviewVersion(format, entry.name),
                monospacePreview = format in setOf("json", "xml"),
                onPreview = onPreviewVersion,
                onRestore = onRestoreVersion,
            )
        }
        Spacer(Modifier.height(16.dp))
        PrimaryButton(if (entry.missing) "Restore" else "Open", Modifier.fillMaxWidth()) { onOpen(entry) }
        if (externalEditActive) {
            QuietButton("Return to external editing") { onReturnExternalEdit() }
        } else if (canEditExternally) {
            QuietButton("Edit in another app") { onEditExternally(entry) }
        }
        Spacer(Modifier.height(4.dp))
        if (pinned) {
            QuietButton("Remove offline copy") { onRemoveOffline(entry) }
        } else if (entry.fileId != null) {
            QuietButton("Keep offline") { onKeep(entry) }
        }
    }
}

internal fun browseRowDescription(
    entry: EntryDto,
    state: DocState?,
    offlinePrepared: Boolean = false,
    fraction: Float?,
    fractionIsUpload: Boolean = false,
    restoring: Boolean,
    location: String?,
    selected: Boolean,
): String {
    val parts = mutableListOf(entry.name)
    if (selected) parts += "selected"
    if (!location.isNullOrBlank() && location != entry.name) parts += "in $location"
    when {
        entry.missing -> parts += if (restoring) {
            "restoring the last saved version"
        } else {
            "missing, tap to restore"
        }
        entry.isDir -> parts += "folder"
        else -> {
            val format = Capabilities.resolve(entry.capability, entry.name)
            parts += Capabilities.label(format)
            parts += StoragePolicy.formatBytes(entry.size)
            parts += fileDate(entry.mtime)
        }
    }
    if (!entry.snippet.isNullOrBlank()) parts += "matching text, ${entry.snippet}"
    if (fraction != null) {
        val percent = (fraction * 100).toInt()
        parts += if (fractionIsUpload) "$percent percent sent to the PC" else "$percent percent complete"
    }
    if (offlinePrepared) parts += "offline ready"
    if (state != null && state != DocState.REMOTE && state != DocState.RECONCILED_WITH_HOST) {
        parts += DocumentStateResolver.label(state)
    }
    return parts.joinToString(", ")
}

@Composable
private fun BrowseRow(
    entry: EntryDto,
    repo: Repository,
    state: DocState?,
    offlinePrepared: Boolean = false,
    fraction: Float?,
    fractionIsUpload: Boolean = false,
    restoring: Boolean = false,
    location: String? = null,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onClick: () -> Unit,
    onKeep: () -> Unit,
    onDetails: () -> Unit,
) {
    val prepared = offlinePrepared
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .background(if (selected) DocColors.Subtle else DocColors.Background)
            .pressable(
                label = when {
                    selectionMode && !entry.missing -> if (selected) "Deselect ${entry.name}" else "Select ${entry.name}"
                    entry.isDir -> "Open folder ${entry.name}"
                    else -> "Open ${entry.name}"
                },
                onLongClick = if (entry.missing) null else onToggleSelect,
                onClick = onClick,
            )
            .padding(start = 16.dp, end = 4.dp, top = 11.dp, bottom = 11.dp)
            .semantics {
                contentDescription = browseRowDescription(
                    entry = entry,
                    state = state,
                    offlinePrepared = offlinePrepared,
                    fraction = fraction,
                    fractionIsUpload = fractionIsUpload,
                    restoring = restoring,
                    location = location,
                    selected = selected,
                )
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionMode) {
            Box(
                Modifier
                    .size(22.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (selected) DocColors.Accent else Color.Transparent)
                    .border(
                        1.dp,
                        if (selected) DocColors.Accent else DocColors.Faint.copy(alpha = 0.6f),
                        RoundedCornerShape(999.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) DocIcon(DocIconKind.Check, DocColors.Elevated, size = 13.dp)
            }
            Spacer(Modifier.width(10.dp))
        }
        BrowseVisual(entry, repo)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                breakingName(entry.name),
                style = MaterialTheme.typography.titleMedium,
                color = if (entry.missing) DocColors.Muted else DocColors.Foreground,
                // A name the user chose wraps before it ever truncates; two
                // lines cover realistic worst cases and the ellipsis is only
                // the final guard beyond them.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!location.isNullOrBlank() && location != entry.name) {
                Spacer(Modifier.height(1.dp))
                Text(
                    location,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!entry.snippet.isNullOrBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    entry.snippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val format = Capabilities.resolve(entry.capability, entry.name)
                val narrowWidth = LocalConfiguration.current.screenWidthDp < 320
                val compactMetadata = LocalConfiguration.current.fontScale >= 1.15f || narrowWidth
                val dateText = fileDate(entry.mtime).replace(' ', '\u00a0')
                if (compactMetadata && !entry.missing && !entry.isDir) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${Capabilities.label(format)} · ${StoragePolicy.formatBytes(entry.size)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            dateText,
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Text(
                        when {
                            entry.missing -> if (restoring) "Restoring the last saved version…" else "Missing · tap to restore"
                            entry.isDir -> if (entry.mtime > 0) "Folder · $dateText" else "Folder"
                            else ->
                                "${Capabilities.label(format)} · ${StoragePolicy.formatBytes(entry.size)} · $dateText"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (entry.missing) DocColors.Danger else DocColors.Faint,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                // A cache hit is an implementation detail, not a state of the
                // document: the copy can evaporate with cache pressure, so
                // badging it blue oversells what the user actually has. States
                // the user chose (pinned) or must act on keep their pills.
                if (state != null &&
                    state != DocState.REMOTE &&
                    state != DocState.CACHED &&
                    state != DocState.OFFLINE_PREPARED &&
                    state != DocState.RECONCILED_WITH_HOST
                ) {
                    Spacer(Modifier.width(8.dp))
                    StatusPill(state)
                }
            }
        }

        when {
            fraction != null -> Text(
                if (fractionIsUpload) "${(fraction * 100).toInt()}% sent" else "${(fraction * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Accent,
                modifier = Modifier.padding(horizontal = 8.dp),
            )

            entry.missing -> Text(
                if (restoring) "Restoring…" else "Missing",
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Danger,
                modifier = Modifier.padding(horizontal = 8.dp),
            )

            prepared -> {
                val narrow = LocalConfiguration.current.screenWidthDp < 320
                if (narrow) {
                    DocIcon(
                        DocIconKind.Cloud,
                        DocColors.Success,
                        size = 17.dp,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                } else {
                    Row(
                        Modifier.padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DocIcon(DocIconKind.Cloud, DocColors.Success, size = 15.dp)
                        Spacer(Modifier.width(4.dp))
                        Text("Offline", style = MaterialTheme.typography.labelSmall, color = DocColors.Success)
                    }
                }
            }

            else -> {
                // Pinning is a decision made once per document, not an everyday
                // act — a cloud on every row priced it as noise. It lives in
                // Details, one tap deeper, and the row reads as a document again.
            }
        }
        IconAction(
            icon = DocIconKind.More,
            label = "Details for ${entry.name}",
            tint = DocColors.Faint,
            onClick = onDetails,
        )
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
    query: String,
    snippets: Map<String, String>,
    pendingCreates: List<OutboxEntity>,
    rootName: String,
    onRetry: () -> Unit,
    onRetryCreate: () -> Unit,
    onRenameCreate: (OutboxEntity) -> Unit,
    onDiscardCreate: (OutboxEntity) -> Unit,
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

        if (pendingCreates.isNotEmpty()) {
            item(key = "pending-offline-header") {
                Column(Modifier.padding(top = 20.dp, bottom = 6.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Being created",
                            style = MaterialTheme.typography.labelSmall,
                            color = DocColors.Muted,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "${pendingCreates.size} waiting",
                            style = MaterialTheme.typography.labelSmall,
                            color = DocColors.Faint,
                        )
                    }
                    Text(
                        "Saved on this phone first. The PC has not confirmed them yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Faint,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
            items(pendingCreates, key = { "offline-pending-${it.opId}" }) { op ->
                PendingCreateRow(
                    op = op,
                    destination = listOfNotNull(
                        rootName,
                        op.dirPath.ifBlank { null },
                        op.fileName,
                    ).joinToString(" / "),
                    onRetry = onRetryCreate,
                    onRename = { onRenameCreate(op) },
                    onDiscard = { onDiscardCreate(op) },
                )
                DividerLine(insetStart = 44)
            }
        }

        val searchTerms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val shownOffline = if (searchTerms.isEmpty()) {
            offline
        } else {
            offline.filter { entry ->
                val haystack = "${entry.name} ${entry.relPath}".lowercase()
                searchTerms.all { haystack.contains(it) } || snippets.containsKey(entry.fileId)
            }
        }
        if (offline.isNotEmpty() && searchTerms.isNotEmpty() && shownOffline.isEmpty()) {
            item(key = "offline-no-match") {
                Text(
                    "No copy on this phone matches. The rest of the share cannot be searched until the PC returns.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
        if (shownOffline.isNotEmpty()) {
            item(key = "offline-header") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 20.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Available without the PC right now",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Muted,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        if (searchTerms.isEmpty()) {
                            "${offline.size} on this phone"
                        } else {
                            "${shownOffline.size} of ${offline.size} match"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Faint,
                    )
                }
            }
            items(shownOffline, key = { "offline-${it.fileId}" }) { entry ->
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
                            .background(if (entry.pinned) DocColors.SuccessSoft else DocColors.Subtle),
                        contentAlignment = Alignment.Center,
                    ) {
                        DocIcon(
                            if (entry.pinned) DocIconKind.Check else fileIcon(Capabilities.forName(entry.name)),
                            if (entry.pinned) DocColors.Success else DocColors.Accent,
                            size = 18.dp,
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
                            if (entry.pinned) {
                                "${StoragePolicy.formatBytes(entry.size)} · verified · protected from cleanup"
                            } else {
                                "${StoragePolicy.formatBytes(entry.size)} · verified copy · may be cleaned up"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
                        )
                        snippets[entry.fileId]?.let { snippet ->
                            if (snippet.isNotBlank()) {
                                Text(
                                    snippet,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DocColors.Muted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 16.dp)
                }
            }
        } else if (offline.isEmpty()) {
            item(key = "offline-empty") {
                Text(
                    "No verified copies are on this phone yet. When the PC is reachable, open a document or tap Offline next to it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    modifier = Modifier.padding(top = 18.dp),
                )
            }
        }
    }
}

/** Actions that apply to the items visibly selected in the list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectionBar(
    count: Int,
    totalBytes: Long,
    busy: String,
    canDelete: Boolean,
    showDocumentActions: Boolean,
    includesFolders: Boolean,
    canMoveCopy: Boolean,
    selectAllLabel: String,
    showSelectAll: Boolean,
    onSelectAll: () -> Unit,
    onKeepOffline: () -> Unit,
    onMove: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (count == 0) {
                        "Select items"
                    } else if (includesFolders) {
                        "$count selected"
                    } else {
                        "$count selected · ${StoragePolicy.formatBytes(totalBytes)}"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = DocColors.Foreground,
                )
                if (busy.isNotEmpty()) {
                    Text(
                        busy,
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showSelectAll) {
                SelectionAction(
                    selectAllLabel,
                    enabled = busy.isEmpty(),
                    accessibilityLabel = "$selectAllLabel in this view",
                    onClick = onSelectAll,
                )
            }
            if (count > 0) {
                SelectionAction("Clear", enabled = busy.isEmpty(), accessibilityLabel = "Clear selection", onClick = onClear)
            }
        }
        if (count > 0) FlowRow(
            Modifier.padding(start = 8.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            if (showDocumentActions) {
                SelectionAction("Keep offline", enabled = busy.isEmpty(), accessibilityLabel = "Keep selected documents offline", onClick = onKeepOffline)
            }
            if (canMoveCopy) {
                SelectionAction("Move", enabled = busy.isEmpty(), accessibilityLabel = "Move selected items", onClick = onMove)
                SelectionAction("Copy", enabled = busy.isEmpty(), accessibilityLabel = "Copy selected items", onClick = onCopy)
            }
            if (canDelete) {
                SelectionAction("Delete", enabled = busy.isEmpty(), danger = true, accessibilityLabel = "Delete selected items", onClick = onDelete)
            }
        }
        DividerLine()
    }
}

@Composable
private fun SelectionAction(
    label: String,
    enabled: Boolean,
    danger: Boolean = false,
    accessibilityLabel: String = label,
    onClick: () -> Unit,
) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = when {
            !enabled -> DocColors.Faint
            danger -> DocColors.Danger
            else -> DocColors.Accent
        },
        modifier = Modifier
            .clip(RoundedCornerShape(DocRadii.sm))
            .pressable(label = accessibilityLabel, enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    )
}

/** Small factual search provenance: what was searched and where the cap is. */
@Composable
private fun ShareSearchStatus(
    loading: Boolean,
    error: String?,
    copiesAnswered: Boolean,
    contentError: String?,
    contentSearch: Boolean,
    contentIndexIncomplete: Boolean,
    indexedFiles: Int,
    unreadableFiles: Int,
    eligibleFiles: Int,
    inventoryTruncated: Boolean,
    matches: Int,
    shown: Int,
    capped: Boolean,
    onRetry: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp),
    ) {
        when {
            loading -> Text(
                "Searching the PC's index…",
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
            )

            error != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (copiesAnswered) {
                        "$error — only copies on this phone could answer, so results below are not the whole share."
                    } else {
                        error
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Warning,
                    modifier = Modifier.weight(1f),
                )
                QuietButton("Retry", onClick = onRetry)
            }

            else -> {
                Text(
                    if (contentSearch) {
                        "Names, paths and readable document text · $matches match${if (matches == 1) "" else "es"}"
                    } else {
                        "Whole-share name/path search · $matches match${if (matches == 1) "" else "es"}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                )
                if (!contentSearch && contentError != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Document text could not be searched, so only names and paths are being matched. $contentError",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Warning,
                    )
                }
                if (contentIndexIncomplete) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "The PC is still preparing text search ($indexedFiles of $eligibleFiles documents). Newly changed documents may be missing yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Warning,
                    )
                }
                if (unreadableFiles > 0) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "$unreadableFiles document${if (unreadableFiles == 1) "" else "s"} could not be text-read. ${if (unreadableFiles == 1) "It is" else "They are"} still matched by name and path.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Warning,
                    )
                }
                if (inventoryTruncated || capped) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        buildString {
                            if (inventoryTruncated) {
                                append("The PC capped the index before every file could be searched. ")
                            }
                            if (capped) append("Showing the first $shown matches. ")
                            append("Use a more specific name or path.")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Warning,
                    )
                }
            }
        }
    }
}

/** Search stays visible; scope, format and sort controls stay one quiet tap away. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrowseToolbar(
    query: String,
    onQuery: (String) -> Unit,
    scope: String,
    onScope: (String) -> Unit,
    filter: String,
    onFilter: (String) -> Unit,
    sort: String,
    onSort: (String) -> Unit,
) {
    var controlsOpen by rememberSaveable { mutableStateOf(false) }
    val controlsActive = scope != "folder" || filter != "all" || sort != "name"
    val activeSummary = buildList {
        if (scope != "folder") add("Whole-share search")
        when (filter) {
            "text" -> add("Text filter")
            "pdf" -> add("PDF filter")
            "image" -> add("Images filter")
            "office" -> add("Office filter")
            "offline" -> add("Offline filter")
        }
        when (sort) {
            "recent" -> add("Recent first")
            "size" -> add("Largest first")
        }
    }.joinToString(" · ")
    val controlsLabel = if (controlsOpen) {
        "Hide search options"
    } else if (controlsActive) {
        "Show search options, filters active"
    } else {
        "Show search options"
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SearchField(
                value = query,
                onValueChange = onQuery,
                placeholder = if (scope == "share") "Search this share" else "Filter this folder",
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(DocRadii.md))
                    .background(if (controlsOpen) DocColors.AccentSoft else DocColors.Elevated)
                    .border(
                        1.dp,
                        if (controlsActive || controlsOpen) DocColors.Accent.copy(alpha = 0.42f) else DocColors.BorderStrong,
                        RoundedCornerShape(DocRadii.md),
                    )
                    .semantics { contentDescription = controlsLabel }
                    .pressable(
                        label = controlsLabel,
                        onClick = { controlsOpen = !controlsOpen },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                DocIcon(
                    DocIconKind.Adjust,
                    if (controlsActive || controlsOpen) DocColors.Accent else DocColors.Faint,
                    size = 17.dp,
                )
                if (controlsActive) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(6.dp)
                            .clip(RoundedCornerShape(DocRadii.pill))
                            .background(DocColors.Accent),
                    )
                }
            }
        }

        if (!controlsOpen && controlsActive) {
            Text(
                activeSummary,
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Accent,
                modifier = Modifier.padding(start = 4.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (controlsOpen) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Search",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                )
                Spacer(Modifier.width(4.dp))
                listOf("folder" to "This folder", "share" to "Whole share").forEach { (id, label) ->
                    val active = scope == id
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (active) androidx.compose.ui.text.font.FontWeight.SemiBold
                            else androidx.compose.ui.text.font.FontWeight.Normal,
                        ),
                        color = if (active) DocColors.Foreground else DocColors.Faint,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DocRadii.sm))
                            .pressable(label = "Search $label", onClick = { onScope(id) })
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    )
                }
            }

            // Filters wrap at enlarged text sizes instead of clipping the last chip
            // behind a hidden horizontal scroll position.
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val filters = listOf(
                    "all" to "All",
                    "text" to "Text",
                    "pdf" to "PDF",
                    "image" to "Images",
                    "office" to "Office",
                    "offline" to "Offline",
                )
                filters.forEach { (id, label) ->
                    Chip(text = label, active = filter == id, onClick = { onFilter(id) })
                }
            }
            // Sorting is one quiet line: the words carry the state, and the active
            // word sits in the text colour with a small rule under it. No third row
            // of pills, and no sentence repeating that folders come first.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Sort",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                )
                Spacer(Modifier.width(4.dp))
                listOf("name" to "Name", "recent" to "Recent", "size" to "Size").forEach { (id, label) ->
                    val active = sort == id
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (active) androidx.compose.ui.text.font.FontWeight.SemiBold
                            else androidx.compose.ui.text.font.FontWeight.Normal,
                        ),
                        color = if (active) DocColors.Foreground else DocColors.Faint,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DocRadii.sm))
                            .pressable(label = "Sort by $label", onClick = { onSort(id) })
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/**
 * A share that is one file. It has no folder to browse, so it gets its own
 * surface: what the file is, where it lives on the PC, and one way to open it.
 */
@Composable
private fun SingleFileShare(
    root: RootDto,
    entry: EntryDto?,
    state: DocState?,
    offlinePrepared: Boolean,
    canEditExternally: Boolean,
    externalEditActive: Boolean,
    externalBusy: Boolean,
    onOpen: () -> Unit,
    onKeep: () -> Unit,
    onRemove: () -> Unit,
    onEditExternally: () -> Unit,
    onReturnExternalEdit: () -> Unit,
) {
    val format = Capabilities.forName(root.name)
    // The host can omit ``path`` for a file share; Gson then leaves a null in a
    // non-null Kotlin field, so never call String methods on it directly.
    val pcPath = root.path.orEmpty()
    val prepared = offlinePrepared
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
    ) {
        SectionLabel("SHARED FILE")
        Spacer(Modifier.height(8.dp))
        Text(
            root.name,
            style = MaterialTheme.typography.headlineSmall,
            color = DocColors.Foreground,
        )
        if (pcPath.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                pcPath,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = DocColors.Faint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildString {
                    append(Capabilities.label(format))
                    if (entry != null && entry.size > 0) {
                        append(" · ").append(StoragePolicy.formatBytes(entry.size))
                    }
                    if (entry != null && entry.rev > 0) append(" · rev ").append(entry.rev)
                    if (prepared) append(" · offline")
                    if (!root.canEdit) append(" · view only")
                },
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Faint,
            )
            if (state != null && state != DocState.REMOTE && !prepared) {
                Spacer(Modifier.width(8.dp))
                StatusPill(state)
            }
        }
        Spacer(Modifier.height(16.dp))
        PrimaryButton(
            text = if (entry != null) "Open document" else "This file is not on the PC right now",
            modifier = Modifier.fillMaxWidth(),
            enabled = entry != null,
            onClick = onOpen,
        )
        if (externalEditActive) {
            QuietButton("Return to external editing", enabled = !externalBusy) { onReturnExternalEdit() }
        } else if (canEditExternally) {
            QuietButton("Edit in another app", enabled = !externalBusy) { onEditExternally() }
        }
        if (entry?.fileId != null) {
            Spacer(Modifier.height(4.dp))
            QuietButton(if (prepared) "Remove offline copy" else "Keep offline") {
                if (prepared) onRemove() else onKeep()
            }
        }
    }
}


/** Drill-in destination picker. The folder being viewed is the destination. */
@Composable
private fun DestinationPickerDialog(
    title: String,
    rootId: String,
    repo: Repository,
    initialPath: String,
    helper: String,
    confirmLabel: String,
    blockedPaths: Set<String> = emptySet(),
    blockedHelp: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var currentPath by remember { mutableStateOf(initialPath.trim('/')) }
    var folders by remember { mutableStateOf<List<EntryDto>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reloadToken by remember { mutableStateOf(0) }
    var showCreateFolder by remember { mutableStateOf(false) }
    var creatingFolder by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun blocked(path: String): Boolean = blockedPaths.any { BatchOperations.sameOrInside(path, it) }
    val destinationBlocked = blocked(currentPath)
    val visibleFolders = folders.filterNot { blocked(it.relPath) }

    LaunchedEffect(currentPath, rootId, reloadToken) {
        loading = true
        loadError = null
        actionError = null
        folders = emptyList()
        val collected = mutableListOf<EntryDto>()
        var after: String? = null
        var failed: String? = null
        while (true) {
            val result = repo.tree(rootId, currentPath, after = after, limit = 800)
            val page = result.getOrNull()
            if (page == null) {
                failed = result.exceptionOrNull()?.message ?: "The PC could not open this folder."
                break
            }
            collected += page.entries.filter { it.isDir && !it.missing }
            // The host orders folders before files. Once the first file appears,
            // no later page can contain another folder in this directory.
            val reachedFiles = page.entries.any { !it.isDir }
            if (reachedFiles || !page.hasMore || page.nextAfter.isNullOrBlank()) break
            after = page.nextAfter
        }
        if (failed == null) {
            folders = collected.distinctBy { it.relPath }
        } else {
            loadError = failed
        }
        loading = false
    }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DocColors.Elevated,
        shape = RoundedCornerShape(22.dp),
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .pressable(
                                enabled = currentPath.isNotBlank(),
                                label = "Go to the parent folder",
                            ) {
                                currentPath = currentPath.substringBeforeLast('/', "")
                            }
                            .padding(horizontal = 6.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DocIcon(
                            DocIconKind.Back,
                            if (currentPath.isBlank()) DocColors.Faint else DocColors.Accent,
                            size = 15.dp,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "Up",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (currentPath.isBlank()) DocColors.Faint else DocColors.Accent,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        currentPath.ifBlank { "Share root" },
                        style = MaterialTheme.typography.labelLarge,
                        color = DocColors.Foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    helper,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
                blockedHelp?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Faint,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 300.dp)
                        .clip(RoundedCornerShape(DocRadii.md))
                        .background(DocColors.Background)
                ) {
                    when {
                        loading -> Text(
                            "Loading folders…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = DocColors.Muted,
                            modifier = Modifier.padding(16.dp),
                        )
                        loadError != null -> Column(Modifier.padding(16.dp)) {
                            Text(
                                "This folder could not be opened",
                                style = MaterialTheme.typography.titleSmall,
                                color = DocColors.Foreground,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                loadError ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = DocColors.Muted,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Retry",
                                style = MaterialTheme.typography.labelLarge,
                                color = DocColors.Accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .pressable(label = "Retry loading folders") { reloadToken += 1 }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                        }
                        visibleFolders.isEmpty() -> Text(
                            if (folders.isEmpty()) "No folders inside here." else "No available destinations inside here.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = DocColors.Muted,
                            modifier = Modifier.padding(16.dp),
                        )
                        else -> LazyColumn {
                            items(visibleFolders, key = { it.relPath }) { folder ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                        .pressable(label = "Open folder ${folder.name}") {
                                            currentPath = folder.relPath.ifBlank {
                                                if (currentPath.isBlank()) folder.name else "$currentPath/${folder.name}"
                                            }
                                        }
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    DocIcon(DocIconKind.Folder, DocColors.Muted, size = 18.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        breakingName(folder.name),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = DocColors.Foreground,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    DocIcon(DocIconKind.Chevron, DocColors.Faint, size = 15.dp)
                                }
                            }
                        }
                    }
                }
                if (destinationBlocked) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "The folder being changed cannot receive its own contents.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Danger,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .pressable(
                            enabled = !loading && loadError == null && !creatingFolder,
                            label = "Create a new folder here",
                        ) { showCreateFolder = true }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DocIcon(
                        DocIconKind.Plus,
                        if (loading || loadError != null || creatingFolder) DocColors.Faint else DocColors.Accent,
                        size = 15.dp,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        if (creatingFolder) "Creating folder…" else "New folder",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (loading || loadError != null || creatingFolder) DocColors.Faint else DocColors.Accent,
                    )
                }
                actionError?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Danger,
                        modifier = Modifier.padding(start = 8.dp, top = 2.dp),
                    )
                }
            }
        },
        confirmButton = {
            Text(
                confirmLabel,
                style = MaterialTheme.typography.labelLarge,
                color = if (loading || loadError != null || destinationBlocked) DocColors.Faint else DocColors.Accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .pressable(enabled = !loading && loadError == null && !destinationBlocked, label = confirmLabel) {
                        onConfirm(currentPath)
                    }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            )
        },
        dismissButton = {
            Text(
                "Cancel",
                style = MaterialTheme.typography.labelLarge,
                color = DocColors.Muted,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .pressable(label = "Cancel") { onDismiss() }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            )
        },
    )

    if (showCreateFolder) {
        TextEntryDialog(
            title = "New folder",
            label = "Folder name",
            initial = "",
            helper = "Created inside ${currentPath.ifBlank { "the share root" }}. The PC checks the name before anything changes.",
            confirmLabel = "Create",
            onDismiss = { showCreateFolder = false },
            onConfirm = { name ->
                showCreateFolder = false
                creatingFolder = true
                actionError = null
                val parentAtStart = currentPath
                scope.launch {
                    val result = repo.createFolderNow(rootId, parentAtStart, name)
                    creatingFolder = false
                    result.onSuccess { newPath ->
                        if (currentPath == parentAtStart) currentPath = newPath
                    }.onFailure { error ->
                        actionError = error.message ?: "The PC refused to create that folder."
                    }
                }
            },
        )
    }
}

/** One text value, checked by the PC before anything changes on disk. */
@Composable
private fun TextEntryDialog(
    title: String,
    label: String,
    initial: String,
    helper: String,
    confirmLabel: String,
    selectInitial: Boolean = false,
    allowBlank: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember {
        mutableStateOf(
            TextFieldValue(
                initial,
                selection = if (selectInitial) TextRange(0, renameSelectionEnd(initial)) else TextRange(initial.length),
            ),
        )
    }
    val canConfirm = allowBlank || value.text.isNotBlank()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DocColors.Elevated,
        shape = RoundedCornerShape(22.dp),
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(label) },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onDone = { if (canConfirm) onConfirm(value.text.trim()) },
                    ),
                    modifier = Modifier.fillMaxWidth().focusRequester(rememberTypingFocus()),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    helper,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
            }
        },
        confirmButton = {
            Text(
                confirmLabel,
                style = MaterialTheme.typography.labelLarge,
                color = if (canConfirm) DocColors.Accent else DocColors.Faint,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .pressable(enabled = canConfirm, label = confirmLabel) {
                        onConfirm(value.text.trim())
                    }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            )
        },
        dismissButton = {
            Text(
                "Cancel",
                style = MaterialTheme.typography.labelLarge,
                color = DocColors.Muted,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .pressable(label = "Cancel") { onDismiss() }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            )
        },
    )
}
