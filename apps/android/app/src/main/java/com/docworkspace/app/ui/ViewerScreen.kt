package com.docworkspace.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.docworkspace.app.core.Capabilities
import com.docworkspace.app.core.OfficeText
import com.docworkspace.app.core.ZipListing
import com.docworkspace.app.core.StoragePolicy
import com.docworkspace.app.core.Tone
import com.docworkspace.app.core.ViewerPolicy
import com.docworkspace.app.core.ThumbnailCache
import com.docworkspace.app.data.CacheEntry
import com.docworkspace.app.data.Repository
import com.docworkspace.app.net.TextPreviewDto
import com.docworkspace.app.net.ArchiveEntryDto
import com.docworkspace.app.net.ArchiveListingDto
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ImagePage(val bitmap: Bitmap, val width: Int, val height: Int)
private data class PdfPage(val bitmap: Bitmap, val pageCount: Int, val pageIndex: Int)

private fun sha256File(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun decodeImage(file: File, maxDimension: Int): ImagePage? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val options = BitmapFactory.Options().apply {
        inSampleSize = ViewerPolicy.imageSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bitmap = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
    return ImagePage(bitmap, bounds.outWidth, bounds.outHeight)
}

private fun renderPdfPage(file: File, pageIndex: Int, widthPx: Int): PdfPage? {
    var descriptor: ParcelFileDescriptor? = null
    var renderer: PdfRenderer? = null
    var page: PdfRenderer.Page? = null
    return try {
        descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        renderer = PdfRenderer(descriptor)
        if (pageIndex !in 0 until renderer.pageCount) return null
        page = renderer.openPage(pageIndex)
        val (width, height) = ViewerPolicy.pdfRenderSize(page.width, page.height, widthPx)
        if (width <= 0 || height <= 0) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        PdfPage(bitmap, renderer.pageCount, pageIndex)
    } catch (_: Exception) {
        null
    } finally {
        runCatching { page?.close() }
        runCatching { renderer?.close() }
        runCatching { descriptor?.close() }
    }
}

/** Validates the only bytes that may be presented or handed over as the original. */
private suspend fun verifiedOriginalFile(entry: CacheEntry?): Pair<File?, String?> {
    if (entry == null) {
        return null to "The verified copy is no longer on this phone. Go back and download it again; nothing was guessed from another file."
    }
    val file = File(entry.localPath)
    if (!file.isFile) {
        return null to "The verified copy is no longer on this phone. Go back and download it again; nothing was guessed from another file."
    }
    if (entry.size >= 0 && file.length() != entry.size) {
        return null to "The copy on this phone no longer has the byte count verified from the PC. DocWorkspace will not present it as the original."
    }
    if (entry.localSha256.length == 64) {
        val actual = withContext(Dispatchers.IO) { sha256File(file) }
        if (!actual.equals(entry.localSha256, ignoreCase = true)) {
            return null to "The copy on this phone no longer matches the bytes verified from the PC. DocWorkspace will not present it as the original."
        }
    }
    return file to null
}

/** Pinch/pan is shared by images and PDF pages without pretending either is editable. */
@Composable
private fun ZoomableBitmap(bitmap: Bitmap, description: String, modifier: Modifier = Modifier) {
    var scale by remember(bitmap) { mutableStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
                .transformable(transformState),
        )
        if (scale > 1.01f) {
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(DocColors.Elevated.copy(alpha = 0.94f))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${(scale * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Muted,
                )
                Spacer(Modifier.width(8.dp))
                QuietButton("Reset") {
                    scale = 1f
                    offset = Offset.Zero
                }
            }
        }
    }
}


@Composable
private fun ViewerDetailRetry(onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(DocRadii.pill))
            .semantics { contentDescription = "Retry detailed preview" }
            .pressable(label = "Retry detailed preview", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "Retry",
            style = MaterialTheme.typography.labelMedium,
            color = DocColors.Accent,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/** Read-only scrollable page of the PC-extracted document text. */

/** A local verified copy always wins over a stream: it plays with no PC at all. */
private fun playbackSource(local: java.io.File?, stream: Repository.StreamTarget?): PlaybackSource =
    if (local != null) {
        PlaybackSource.VerifiedFile(local)
    } else {
        val target = stream!!
        PlaybackSource.HostStream(target.url, target.client, target.token)
    }

@Composable
private fun TextPreviewBody(preview: TextPreviewDto, spreadsheet: Boolean = false) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        when (preview.status) {
            "ready" -> {
                // Marked sections (slides, sheets with captions, speaker notes)
                // read as titled blocks; inside one, tab-carrying rows still form
                // a table and plain lines read as text. Unmarked spreadsheets
                // keep their original single-table path.
                val markedSections = remember(preview.text) { com.docworkspace.app.core.SpreadsheetRows.parseMarkedSections(preview.text) }
                val sections = if (spreadsheet) com.docworkspace.app.core.SpreadsheetRows.parseSections(preview.text) else null
                if (markedSections != null) {
                    markedSections.forEach { section ->
                        if (section.title != null) {
                            Text(
                                section.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = DocColors.Foreground,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                            )
                        }
                        val rows = section.lines.map { it.split('\t') }
                        if (rows.any { it.size > 1 }) {
                            val width = rows.maxOf { it.size }
                            SpreadsheetTable(rows.map { row -> row + List(width - row.size) { "" } })
                        } else {
                            section.lines.forEach { line ->
                                Text(
                                    line,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = DocColors.Foreground,
                                )
                            }
                        }
                    }
                } else if (sections != null) {
                    sections.forEach { section ->
                        if (section.title != null) {
                            Text(
                                section.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = DocColors.Foreground,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                            )
                        }
                        SpreadsheetTable(section.rows)
                    }
                } else {
                SelectionContainer {
                    // Structure marks turn the flat extraction back into a
                    // document: heading lines get their weight and size, the
                    // rest reads as ordinary text. Marks only exist for docx
                    // today, and docx extraction leaves no blank edges, so the
                    // PDF blank-edge trim stays on the unmarked path. One
                    // AnnotatedString keeps this a single cheap composable.
                    val marks = remember(preview.structure) { parseStructureMarks(preview.structure) }
                    val bodyStyle = MaterialTheme.typography.bodyMedium
                    if (marks.isEmpty()) {
                        Text(
                            preview.text.trim(),
                            style = bodyStyle,
                            color = DocColors.Foreground,
                        )
                    } else {
                        Text(
                            remember(preview.text, marks) { structuredText(preview.text, marks, bodyStyle) },
                            style = bodyStyle,
                            color = DocColors.Foreground,
                        )
                    }
                }
                }
                if (preview.truncated) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Preview shortened — open the original for the full document.",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Warning,
                    )
                }
            }
            "pending" -> PreviewNotice("The PC is still reading this file's text. Try again shortly.")
            "empty" -> PreviewNotice("No readable text was found in this file.")
            else -> PreviewNotice("The PC could not read text from this file. Open the original to view it.")
        }
    }
}

/** Extracted spreadsheet rows drawn as a calm grid: header weight on the
 *  first row, hairline separators, wide sheets scroll sideways. */
/** `line:level` pairs from the extractor, decoded once. */
private fun parseStructureMarks(structure: String): Map<Int, Int> {
    if (structure.isBlank()) return emptyMap()
    val out = HashMap<Int, Int>()
    structure.split(',').forEach { pair ->
        val parts = pair.split(':')
        val line = parts.getOrNull(0)?.toIntOrNull()
        val level = parts.getOrNull(1)?.toIntOrNull()
        if (line != null && level != null && level in 1..3) out[line] = level
    }
    return out
}

/** Flat extraction plus its heading structure as one annotated string. */
private fun structuredText(text: String, marks: Map<Int, Int>, bodyStyle: androidx.compose.ui.text.TextStyle): androidx.compose.ui.text.AnnotatedString {
    if (marks.isEmpty()) return androidx.compose.ui.text.AnnotatedString(text)
    val lines = text.split('\n')
    return androidx.compose.ui.text.buildAnnotatedString {
        var wroteContent = false
        lines.forEachIndexed { index, line ->
            val level = marks[index]
            // A heading straight against the paragraph above reads cramped;
            // documents breathe before their headings. One empty line gives
            // that room — presentation spacing only, the words never change.
            if (level != null && wroteContent && line.isNotBlank()) append('\n')
            val start = length
            append(line)
            applyHeading(level, start, length, bodyStyle)
            append('\n')
            if (line.isNotBlank()) wroteContent = true
        }
    }
}

private fun androidx.compose.ui.text.AnnotatedString.Builder.applyHeading(
    level: Int?,
    start: Int,
    end: Int,
    bodyStyle: androidx.compose.ui.text.TextStyle,
) {
    if (level == null || end <= start) return
    val scale = when (level) {
        1 -> 1.45f
        2 -> 1.22f
        else -> 1.1f
    }
    addStyle(
        androidx.compose.ui.text.SpanStyle(
            fontSize = bodyStyle.fontSize * scale,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        ),
        start,
        end,
    )
}

/** Read-only archive contents: what the zip itself records. Rows are calm
 *  list lines; the note underneath keeps the presentation-data truth visible. */
@Composable
private fun ArchiveBody(listing: ArchiveListingDto, onOpenEntry: (ArchiveEntryDto) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (listing.entries.isEmpty()) {
            PreviewNotice("This archive is empty")
        } else {
            listing.entries.forEach { item ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (item.isDir) {
                                Modifier
                            } else {
                                Modifier.pressable(
                                    label = "Read ${item.path} inside the archive",
                                    onClick = { onOpenEntry(item) },
                                )
                            },
                        )
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FileTypeTile(
                        name = item.path.substringAfterLast('/'),
                        capability = com.docworkspace.app.core.Capabilities.forName(item.path),
                        isDir = item.isDir,
                        size = 24.dp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        breakingName(item.path),
                        style = MaterialTheme.typography.bodyMedium,
                        color = DocColors.Foreground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!item.isDir) {
                        Spacer(Modifier.width(10.dp))
                        Text(
                            StoragePolicy.formatBytes(item.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Muted,
                        )
                    }
                }
                DividerLine()
            }
            Text(
                buildString {
                    append("${listing.entryCount} ${if (listing.entryCount == 1) "item" else "items"} · ")
                    append("${StoragePolicy.formatBytes(listing.totalSize)} unpacked")
                    if (listing.shortened) append(" · listing shortened")
                    append(" · read-only here")
                },
                style = MaterialTheme.typography.bodySmall,
                color = DocColors.Muted,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            )
        }
    }
}

/** Read-only text of one entry inside the archive. The path header keeps
 *  where-you-are honest; the note carries the presentation-data truth. */
@Composable
private fun ArchiveEntryBody(
    path: String,
    reading: com.docworkspace.app.net.ArchiveEntryTextDto?,
    error: String?,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .pressable(label = "Back to the archive contents", onClick = onBack)
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DocIcon(DocIconKind.Back, DocColors.Accent, size = 15.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                "Archive contents",
                style = MaterialTheme.typography.bodyMedium,
                color = DocColors.Accent,
            )
        }
        DividerLine()
        Text(
            breakingName(path),
            style = MaterialTheme.typography.titleSmall,
            color = DocColors.Foreground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
        )
        DividerLine()
        when {
            error != null -> PreviewNotice(error)
            reading == null -> PreviewNotice("Reading inside the archive…")
            else -> {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Text(
                        reading.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = DocColors.Foreground,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    )
                    Text(
                        buildString {
                            append("Read-only inside the archive")
                            if (reading.truncated) append(" · shortened here, the archive holds the rest")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Muted,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SpreadsheetTable(rows: List<List<String>>) {
    val cellWidth = 132.dp
    val columns = rows.maxOf { it.size }.coerceAtLeast(1)
    // Inside a horizontal scroll the width constraint is unbounded, so a
    // fillMaxWidth hairline collapses to nothing. Every row and rule gets the
    // table's real width instead — this is why the grid lines were invisible.
    val tableWidth = cellWidth * columns
    Column(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        rows.forEachIndexed { rowIndex, row ->
            Row(Modifier.width(tableWidth)) {
                row.forEach { cell ->
                    Text(
                        cell,
                        modifier = Modifier
                            .width(cellWidth)
                            .padding(end = 16.dp, top = 7.dp, bottom = 7.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (rowIndex == 0) FontWeight.SemiBold else FontWeight.Normal,
                        color = DocColors.Foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(Modifier.width(tableWidth).height(1.dp).background(DocColors.Border))
        }
    }
}

@Composable
private fun PreviewNotice(message: String) {
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        DocIcon(DocIconKind.Document, DocColors.Faint, size = 34.dp)
        Spacer(Modifier.height(12.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = DocColors.Muted)
    }
}

@Composable
fun ViewerLoading(label: String) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SkeletonBlock(height = 180, widthFraction = 0.72f)
        Spacer(Modifier.height(14.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = DocColors.Muted)
    }
}

@Composable
private fun KeepOfflineAction(progress: Float?, onClick: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = progress == null, onClick = onClick)
            .semantics {
                contentDescription = if (progress == null) "Keep offline" else "Keeping offline"
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        if (progress != null) {
            CircularProgressIndicator(
                progress = { progress },
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = DocColors.Accent,
            )
        } else {
            DocIcon(DocIconKind.Download, DocColors.Accent, size = 21.dp)
        }
    }
}

/**
 * A real in-workspace viewer for formats DocWorkspace does not edit. Bytes
 * still come only from the verified cache/offline copy; an external app remains
 * a choice, never a requirement for seeing the document.
 */
@Composable
fun ViewerScreen(controller: AppController, target: ViewerTarget) {
    BackHandler { controller.closeViewer() }
    val context = LocalContext.current
    val repo = controller.repo
    val scope = rememberCoroutineScope()
    val capability = Capabilities.resolve(target.capability, target.name)
    // Event handlers can outlive one composition while the viewer moves from
    // image to image. Always read the latest target inside them; otherwise a
    // skipped button composition can hand the previous image to another app.
    val currentTarget by rememberUpdatedState(target)
    var loading by remember(target.fileId) { mutableStateOf(true) }
    var problem by remember(target.fileId) { mutableStateOf<String?>(null) }
    var localFile by remember(target.fileId) { mutableStateOf<File?>(null) }
    var entrySize by remember(target.fileId) { mutableStateOf(0L) }
    var entryRev by remember(target.fileId) { mutableStateOf(0L) }
    var entryPinned by remember(target.fileId) { mutableStateOf(false) }
    var image by remember(target.fileId) { mutableStateOf<ImagePage?>(null) }
    var derivedPreview by remember(target.fileId) { mutableStateOf(false) }
    var detailUnavailable by remember(target.fileId) { mutableStateOf(false) }
    var openingOutside by remember(target.fileId) { mutableStateOf(false) }
    var pdfPageIndex by rememberSaveable(target.fileId) { mutableStateOf(0) }
    // Playback position is presentation state, not document data, so it lives
    // in preferences: durable across sessions without touching the cache schema.
    val mediaPositions = remember { context.getSharedPreferences("media_positions", 0) }
    val positionKey = "pos:${target.fileId}"
    var mediaPosition by rememberSaveable(target.fileId) {
        mutableStateOf(mediaPositions.getInt(positionKey, 0))
    }
    var pdfPage by remember(target.fileId) { mutableStateOf<PdfPage?>(null) }
    var pdfPageCount by remember(target.fileId) { mutableStateOf(0) }
    var pageLoading by remember(target.fileId) { mutableStateOf(false) }
    var textPreview by remember(target.fileId) { mutableStateOf<TextPreviewDto?>(null) }
    var archiveListing by remember(target.fileId) { mutableStateOf<ArchiveListingDto?>(null) }
    var openEntryPath by remember(target.fileId) { mutableStateOf<String?>(null) }
    var openEntryText by remember(target.fileId) { mutableStateOf<com.docworkspace.app.net.ArchiveEntryTextDto?>(null) }
    var openEntryError by remember(target.fileId) { mutableStateOf<String?>(null) }

    LaunchedEffect(openEntryPath) {
        val path = openEntryPath ?: return@LaunchedEffect
        openEntryText = null
        openEntryError = null
        // The binary and size gates live here, not at the tap: this effect is
        // the only honest decision point, so a reset can never bypass them.
        // Binary bytes would render as noise — the same rule the viewer
        // already holds for whole files.
        if (!Capabilities.isText(Capabilities.forName(path))) {
            openEntryError = "This entry is not text, so it cannot be read in place. Open the original archive instead."
            return@LaunchedEffect
        }
        // Verified local bytes first, exactly like the listing itself: a
        // pinned archive reads its entries with no PC at all.
        val local = localFile
        if (local != null) {
            val read = withContext(Dispatchers.IO) { ZipListing.readEntryText(local, path) }
            if (read != null) {
                openEntryText = com.docworkspace.app.net.ArchiveEntryTextDto(
                    ok = true,
                    status = "ready",
                    path = path,
                    size = read.size,
                    text = read.text,
                    truncated = read.truncated,
                )
            } else {
                openEntryError = "This entry could not be read inside the archive."
            }
        } else {
            val result = withContext(Dispatchers.IO) { repo.archiveEntryText(target.fileId, path) }
            result.onSuccess { dto ->
                if (dto.status == "too_large") {
                    openEntryError = "This entry is too large to read in place. Open the original archive instead."
                } else {
                    openEntryText = dto
                }
            }.onFailure { failure ->
                openEntryError = failure.message ?: "The PC could not read this entry."
            }
        }
    }
    var unsupportedFormat by remember(target.fileId) { mutableStateOf(false) }
    var streamTarget by remember(target.fileId) { mutableStateOf<Repository.StreamTarget?>(null) }
    var pinProgress by remember(target.fileId) { mutableStateOf<Float?>(null) }

    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val renderWidth = remember(configuration.screenWidthDp, density.density) {
        (configuration.screenWidthDp * density.density).toInt()
    }
    // docx/xlsx/pptx read from the PC's extracted search text — the original
    // binary is only downloaded if the user explicitly opens it outside.
    val isTextPreview = Capabilities.canTextPreview(target.name, target.size)
    val isArchive = target.name.endsWith(".zip", ignoreCase = true)

    suspend fun loadViewerPreview(): Boolean {
        if (target.rev <= 0) return false
        val previewFile = withContext(Dispatchers.IO) {
            repo.thumbnailFile(target.fileId, target.rev, ThumbnailCache.VIEWER_EDGE)
        } ?: return false
        val decodedPreview = withContext(Dispatchers.Default) { decodeImage(previewFile, 2048) } ?: return false
        image = decodedPreview
        derivedPreview = true
        detailUnavailable = false
        entrySize = target.size.coerceAtLeast(0)
        entryRev = target.rev
        entryPinned = false
        return true
    }

    fun retryDetail() {
        if (loading) return
        detailUnavailable = false
        loading = true
        scope.launch {
            val loaded = loadViewerPreview()
            detailUnavailable = !loaded
            loading = false
        }
    }

    LaunchedEffect(target.fileId) {
        loading = true
        problem = null
        image = null
        localFile = null
        derivedPreview = false
        detailUnavailable = false
        if (isArchive) {
            // An archive is a container, not a document: the honest surface is
            // its real contents. Verified local bytes first so a pinned copy
            // lists with no PC at all; otherwise the PC reads the directory
            // without anyone downloading the archive itself.
            val offlineEntry = withContext(Dispatchers.IO) { repo.cached(target.fileId) }
            val verifiedLocal = verifiedOriginalFile(offlineEntry).first
            var listed = false
            if (verifiedLocal != null) {
                val local = withContext(Dispatchers.IO) { ZipListing.list(verifiedLocal) }
                if (local != null) {
                    archiveListing = ArchiveListingDto(
                        ok = true,
                        status = "ready",
                        entries = local.entries.map { ArchiveEntryDto(it.path, it.size, it.isDir) },
                        entryCount = local.entryCount,
                        shortened = local.shortened,
                        totalSize = local.totalSize,
                    )
                    localFile = verifiedLocal
                    entrySize = offlineEntry?.size ?: target.size.coerceAtLeast(0)
                    entryRev = offlineEntry?.rev ?: target.rev
                    entryPinned = offlineEntry?.pinned == true
                    listed = true
                }
            }
            if (!listed) {
                val result = withContext(Dispatchers.IO) { repo.archiveListing(target.fileId) }
                result.onSuccess { dto ->
                    archiveListing = dto
                    derivedPreview = true
                    entrySize = target.size.coerceAtLeast(0)
                    entryRev = target.rev
                }.onFailure { failure ->
                    problem = if (verifiedLocal == null) {
                        "The PC could not read this archive. Open the original instead."
                    } else {
                        failure.message ?: "This copy could not be read as an archive."
                    }
                }
            }
            loading = false
            return@LaunchedEffect
        }
        if (isTextPreview) {
            // Verified local bytes come first: extracting on the phone is
            // instant and keeps pinned copies readable with no PC at all.
            val offlineEntry = withContext(Dispatchers.IO) { repo.cached(target.fileId) }
            val verifiedLocal = verifiedOriginalFile(offlineEntry).first
            var rendered = false
            if (verifiedLocal != null) {
                val extracted = withContext(Dispatchers.IO) {
                    OfficeText.extract(verifiedLocal, Capabilities.extension(target.name))
                }
                if (extracted != null) {
                    textPreview = TextPreviewDto(
                        ok = true,
                        fileId = target.fileId,
                        rev = target.rev,
                        status = if (extracted.text.isBlank()) "empty" else "ready",
                        truncated = extracted.truncated,
                        text = extracted.text,
                        structure = extracted.structure,
                    )
                    // This is the document itself, not a PC derivative: the
                    // provenance line falls back to the offline/cached label.
                    derivedPreview = false
                    localFile = verifiedLocal
                    entrySize = offlineEntry?.size ?: target.size.coerceAtLeast(0)
                    entryRev = offlineEntry?.rev ?: target.rev
                    entryPinned = offlineEntry?.pinned == true
                    rendered = true
                }
            }
            if (!rendered) {
                val result = withContext(Dispatchers.IO) { repo.textPreview(target.fileId) }
                result.onSuccess { dto ->
                    textPreview = dto
                    derivedPreview = true
                    entrySize = target.size.coerceAtLeast(0)
                    entryRev = if (dto.rev > 0) dto.rev else target.rev
                }.onFailure {
                    problem = if (verifiedLocal == null) {
                        "The PC could not provide a text preview for this file. Open the original instead."
                    } else {
                        "This copy could not be read as a document. Open the original instead."
                    }
                }
            }
            loading = false
            return@LaunchedEffect
        }
        var currentEntry = withContext(Dispatchers.IO) { repo.cached(target.fileId) }
        var verified = verifiedOriginalFile(currentEntry)

        if (capability == "image") {
            var imageFile = verified.first
            if (imageFile == null) {
                // A full-screen look should not cost the original bytes. The PC
                // proves the derivative against its indexed source hash before
                // sending it; it remains presentation data, never the document.
                // If browsing already earned the small row derivative, paint it
                // immediately instead of leaving paper-blank space while the
                // larger edge arrives. It is still the same revision-scoped PC
                // preview, merely at a lower resolution.
                var quickPreviewShown = false
                if (target.rev > 0) {
                    val quickFile = withContext(Dispatchers.IO) {
                        repo.existingThumbnailFile(target.fileId, target.rev, ThumbnailCache.ROW_EDGE)
                    }
                    if (quickFile != null) {
                        val decodedQuick = withContext(Dispatchers.Default) { decodeImage(quickFile, 2048) }
                        if (decodedQuick != null) {
                            image = decodedQuick
                            derivedPreview = true
                            entrySize = target.size.coerceAtLeast(0)
                            entryRev = target.rev
                            entryPinned = false
                            quickPreviewShown = true
                        }
                    }
                }
                if (loadViewerPreview()) {
                    loading = false
                    return@LaunchedEffect
                }
                if (quickPreviewShown) {
                    // The small derivative is useful, but it is not the detail the
                    // viewer promised. Say so and keep a retry instead of silently
                    // letting the lower-resolution preview masquerade as final.
                    detailUnavailable = true
                    loading = false
                    return@LaunchedEffect
                }

                // No verified original and no usable derivative: try once for
                // the authoritative bytes rather than presenting empty space.
                val prepared = withContext(Dispatchers.IO) {
                    repo.download(
                        fileId = target.fileId,
                        rootId = target.rootId,
                        relPath = target.relPath,
                        name = target.name,
                        expectedSize = target.size,
                        pin = false,
                    )
                }
                if (!prepared.success) {
                    problem = prepared.message ?: "The image could not be downloaded from the PC. Nothing was presented as the original."
                    loading = false
                    return@LaunchedEffect
                }
                currentEntry = withContext(Dispatchers.IO) { repo.cached(target.fileId) }
                verified = verifiedOriginalFile(currentEntry)
                imageFile = verified.first
            }
            val original = imageFile
            if (original == null) {
                problem = verified.second ?: "The verified copy is unavailable. Nothing was presented as the original."
                loading = false
                return@LaunchedEffect
            }
            localFile = original
            entrySize = currentEntry?.size ?: target.size.coerceAtLeast(0)
            entryRev = currentEntry?.rev ?: target.rev
            entryPinned = currentEntry?.pinned == true
            val decoded = withContext(Dispatchers.Default) { decodeImage(original, 2048) }
            if (decoded == null) {
                problem = "Android could not decode this image. The verified file is still intact; open it in an image app instead."
            } else {
                image = decoded
            }
        } else if (capability == "pdf") {
            var original = verified.first
            if (original == null) {
                // Progressive reading: the PC's extracted text costs one small
                // call while the verified original downloads. A large document
                // becomes readable in seconds instead of after its whole transfer.
                val downloadJob = async(Dispatchers.IO) {
                    repo.download(
                        fileId = target.fileId,
                        rootId = target.rootId,
                        relPath = target.relPath,
                        name = target.name,
                        expectedSize = target.size,
                        pin = false,
                    )
                }
                val preview = withContext(Dispatchers.IO) {
                    repo.textPreview(target.fileId).getOrNull()
                }
                if (!downloadJob.isCompleted &&
                    preview != null && preview.status == "ready" && preview.text.isNotBlank()
                ) {
                    textPreview = preview
                    derivedPreview = true
                    entrySize = target.size.coerceAtLeast(0)
                    entryRev = if (preview.rev > 0) preview.rev else target.rev
                    loading = false
                }
                val prepared = downloadJob.await()
                if (!prepared.success) {
                    if (textPreview == null) {
                        problem = prepared.message ?: "The document could not be downloaded from the PC. Nothing was presented as the original."
                    }
                    loading = false
                    return@LaunchedEffect
                }
                currentEntry = withContext(Dispatchers.IO) { repo.cached(target.fileId) }
                verified = verifiedOriginalFile(currentEntry)
                original = verified.first
                if (original == null) {
                    if (textPreview == null) {
                        problem = verified.second ?: "The verified copy is unavailable. Nothing was presented as the original."
                    }
                    loading = false
                    return@LaunchedEffect
                }
                // Real bytes arrived: the page renderer takes over from the text.
                textPreview = null
                derivedPreview = false
            }
            localFile = original
            entrySize = currentEntry?.size ?: target.size.coerceAtLeast(0)
            entryRev = currentEntry?.rev ?: target.rev
            entryPinned = currentEntry?.pinned == true
        } else if (capability == "video" || capability == "audio") {
            val original = verified.first
            if (original != null) {
                localFile = original
                entrySize = currentEntry?.size ?: target.size.coerceAtLeast(0)
                entryRev = currentEntry?.rev ?: target.rev
                entryPinned = currentEntry?.pinned == true
            } else {
                // No local copy: play straight from the PC over the pinned,
                // authenticated connection instead of waiting out a full
                // download. Streaming is presentation playback — nothing is
                // stored, nothing masquerades as the verified original, and
                // the provenance line says so.
                val stream = withContext(Dispatchers.IO) { repo.streamTarget(target.fileId) }
                if (stream == null || stream.token == null) {
                    problem = verified.second ?: "The verified copy is unavailable and the PC cannot be reached for playback."
                    loading = false
                    return@LaunchedEffect
                }
                streamTarget = stream
                entrySize = target.size.coerceAtLeast(0)
                entryRev = target.rev
            }
        } else {
            val original = verified.first
            if (original == null) {
                problem = verified.second ?: "The verified copy is unavailable. Nothing was presented as the original."
                loading = false
                return@LaunchedEffect
            }
            localFile = original
            entrySize = currentEntry?.size ?: target.size.coerceAtLeast(0)
            entryRev = currentEntry?.rev ?: target.rev
            entryPinned = currentEntry?.pinned == true
            if (capability !in setOf("pdf", "audio", "video")) {
                // An opaque binary is never blank space or hexadecimal noise:
                // say honestly that this format opens elsewhere, with the
                // verified copy already in hand for exactly that handoff.
                unsupportedFormat = true
            }
        }
        loading = false
    }

    // The likeliest next gesture in a photo view is moving one step either way.
    // Prepare only those bounded derivatives; never prefetch original bytes.
    LaunchedEffect(target.fileId, image != null) {
        if (capability != "image" || image == null) return@LaunchedEffect
        if (target.imageSequenceIndex !in target.imageSequence.indices) return@LaunchedEffect
        val neighbors = listOfNotNull(
            target.imageSequence.getOrNull(target.imageSequenceIndex - 1),
            target.imageSequence.getOrNull(target.imageSequenceIndex + 1),
        )
        withContext(Dispatchers.IO) {
            neighbors.forEach { item ->
                if (item.rev > 0) repo.thumbnailFile(item.fileId, item.rev, ThumbnailCache.VIEWER_EDGE)
            }
        }
    }

    LaunchedEffect(localFile?.absolutePath, pdfPageIndex, renderWidth) {
        if (capability != "pdf") return@LaunchedEffect
        val file = localFile ?: return@LaunchedEffect
        pdfPage = null
        pageLoading = true
        val rendered = withContext(Dispatchers.Default) { renderPdfPage(file, pdfPageIndex, renderWidth) }
        if (rendered == null) {
            problem = "Android could not render this PDF page. The verified file is still intact; open it in a PDF app instead."
        } else if (rendered.pageIndex == pdfPageIndex) {
            pdfPage = rendered
            pdfPageCount = rendered.pageCount
            problem = null
        }
        pageLoading = false
    }

    fun launchVerifiedOutside(file: File) {
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val currentCapability = Capabilities.resolve(currentTarget.capability, currentTarget.name)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, Capabilities.externalMime(currentCapability, currentTarget.mime, currentTarget.name))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            controller.setNotice(
                "No app can open this file",
                "The verified copy on this phone is intact, but no installed app handles ${Capabilities.label(Capabilities.resolve(currentTarget.capability, currentTarget.name))}.",
                Tone.WARNING,
            )
        } catch (_: Exception) {
            controller.setNotice(
                "Could not hand this file over",
                "The verified copy on this phone is intact.",
                Tone.DANGER,
            )
        }
    }

    fun keepOffline() {
        if (pinProgress != null) return
        pinProgress = 0f
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.download(
                    fileId = target.fileId,
                    rootId = target.rootId,
                    relPath = target.relPath,
                    name = target.name,
                    expectedSize = target.size,
                    pin = true,
                    onProgress = { fraction -> pinProgress = fraction },
                )
            }
            pinProgress = null
            if (result.success) {
                // The copy now on this phone is the authoritative bytes: refresh
                // provenance honestly. Playback or preview in progress is not
                // interrupted; the next open uses the local copy directly.
                val refreshed = withContext(Dispatchers.IO) { repo.cached(target.fileId) }
                if (refreshed != null) {
                    entryPinned = refreshed.pinned
                    entrySize = refreshed.size
                    entryRev = refreshed.rev
                    if (localFile == null && java.io.File(refreshed.localPath).isFile) {
                        localFile = java.io.File(refreshed.localPath)
                    }
                }
                controller.setNotice(
                    "Kept on this phone",
                    "${target.name} is downloaded and verified. It stays available without the PC.",
                    Tone.SUCCESS,
                )
            } else {
                controller.setNotice("Not downloaded", result.message ?: "Try again", Tone.DANGER)
            }
        }
    }

    fun openOutside() {
        val existing = localFile
        if (existing != null) {
            launchVerifiedOutside(existing)
            return
        }
        if (openingOutside) return
        scope.launch {
            openingOutside = true
            // A derived preview is never handed to another app as if it were the
            // document. External opening explicitly earns the authoritative bytes.
            val prepared = withContext(Dispatchers.IO) {
                repo.download(
                    fileId = currentTarget.fileId,
                    rootId = currentTarget.rootId,
                    relPath = currentTarget.relPath,
                    name = currentTarget.name,
                    expectedSize = currentTarget.size,
                    pin = false,
                )
            }
            openingOutside = false
            if (!prepared.success) {
                controller.setNotice(
                    "Original not downloaded",
                    prepared.message ?: "The PC did not send the original file.",
                    Tone.DANGER,
                )
                return@launch
            }
            val entry = withContext(Dispatchers.IO) { repo.cached(currentTarget.fileId) }
            val verified = verifiedOriginalFile(entry)
            val file = verified.first
            if (file != null) {
                localFile = file
                launchVerifiedOutside(file)
            } else {
                controller.setNotice(
                    "Original not verified",
                    verified.second ?: "The downloaded bytes could not be verified.",
                    Tone.DANGER,
                )
            }
        }
    }

    fun openImageAt(index: Int) {
        val item = currentTarget.imageSequence.getOrNull(index) ?: return
        controller.openViewer(
            ViewerTarget(
                fileId = item.fileId,
                name = item.name,
                rootId = item.rootId,
                relPath = item.relPath,
                capability = item.capability,
                mime = item.mime,
                size = item.size,
                rev = item.rev,
                imageSequence = currentTarget.imageSequence,
                imageSequenceIndex = index,
            ),
        )
    }

    val openLabel = when {
        openingOutside -> "Opening…"
        derivedPreview -> "Open original"
        else -> "Open externally"
    }
    val stateLabel = when {
        derivedPreview -> "PC preview"
        entryPinned -> "protected offline"
        streamTarget != null && localFile == null -> "streaming from PC"
        else -> "cached copy"
    }
    // The revision number is sync bookkeeping, not a fact about the document —
    // leaving it out keeps the provenance line readable next to the action.
    // Provenance leads the facts line: whether this is the protected offline
    // copy or a PC presentation is the one fact that must never ellipsize
    // away, and leading position is the last place truncation reaches.
    val mediaFacts = listOfNotNull(
        stateLabel,
        Capabilities.label(capability),
        if (entrySize > 0) StoragePolicy.formatBytes(entrySize) else null,
    ).joinToString(" · ")
        // A value never wraps away from its unit: "36.1 KB" breaks as one
        // piece or not at all.
        .replace(Regex("(\\d) ([KMGT]?B)"), "$1\u00A0$2")
    val stackedHeader = configuration.fontScale >= 1.3f

    Column(
        Modifier
            .fillMaxSize()
            .background(DocColors.Background)
            .safeDrawingPadding(),
    ) {
        if (stackedHeader) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 12.dp, top = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconAction(DocIconKind.Back, "Back to files", onClick = { controller.closeViewer() })
                    Column(Modifier.weight(1f)) {
                        Text(
                            breakingName(target.name),
                            style = MaterialTheme.typography.titleLarge,
                            color = DocColors.Foreground,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            mediaFacts,
                            style = MaterialTheme.typography.bodySmall,
                            color = DocColors.Faint,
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
                    if (!entryPinned) {
                        KeepOfflineAction(pinProgress) { keepOffline() }
                        Spacer(Modifier.width(6.dp))
                    }
                    QuietButton(openLabel, enabled = !openingOutside, onClick = { openOutside() })
                }
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(DocIconKind.Back, "Back to files", onClick = { controller.closeViewer() })
                Column(Modifier.weight(1f)) {
                    Text(
                        breakingName(target.name),
                        style = MaterialTheme.typography.titleLarge,
                        color = DocColors.Foreground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        mediaFacts,
                        style = MaterialTheme.typography.bodySmall,
                        color = DocColors.Faint,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!entryPinned) {
                    KeepOfflineAction(pinProgress) { keepOffline() }
                    Spacer(Modifier.width(4.dp))
                }
                QuietButton(openLabel, enabled = !openingOutside, onClick = { openOutside() })
            }
        }

        val edgeToEdgeMedia = capability == "video" || capability == "audio"
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = if (edgeToEdgeMedia) 0.dp else 12.dp)
                .clip(if (edgeToEdgeMedia) RectangleShape else RoundedCornerShape(DocRadii.xl))
                .background(if (capability == "pdf") DocColors.Elevated else DocColors.Background),
        ) {
            when {
                loading && image == null -> ViewerLoading(if (capability == "image") "Opening the image…" else "Opening the verified copy…")
                problem != null && image == null && pdfPage == null -> Column(
                    Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DocIcon(if (capability == "pdf") DocIconKind.Pdf else DocIconKind.Image, DocColors.Warning, size = 34.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Could not show it here",
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        problem.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = DocColors.Muted,
                    )
                    Spacer(Modifier.height(12.dp))
                    QuietButton("Try another app", onClick = { openOutside() })
                }
                unsupportedFormat -> Column(
                    Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DocIcon(DocIconKind.Document, DocColors.Faint, size = 34.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "No preview for this format",
                        style = MaterialTheme.typography.titleMedium,
                        color = DocColors.Foreground,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "The verified copy is on this phone. Open it in another app to use it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = DocColors.Muted,
                    )
                }
                isArchive && openEntryPath != null -> ArchiveEntryBody(
                    path = openEntryPath!!,
                    reading = openEntryText,
                    error = openEntryError,
                    onBack = { openEntryPath = null },
                )
                isArchive && archiveListing != null -> ArchiveBody(archiveListing!!) { item ->
                    openEntryPath = item.path
                }
                isTextPreview && textPreview != null -> TextPreviewBody(textPreview!!, spreadsheet = capability == "spreadsheet")
                capability == "image" && image != null -> ZoomableBitmap(
                    bitmap = image!!.bitmap,
                    description = "${target.name}, image",
                    modifier = Modifier.fillMaxSize(),
                )
                capability == "pdf" -> {
                    val page = pdfPage
                    if (page != null) {
                        ZoomableBitmap(
                            bitmap = page.bitmap,
                            description = "${target.name}, page ${pdfPageIndex + 1} of ${page.pageCount}",
                            modifier = Modifier
                                .fillMaxSize()
                                .semantics { contentDescription = "PDF page ${pdfPageIndex + 1} of ${page.pageCount}" },
                        )
                    } else if (pageLoading) {
                        ViewerLoading("Rendering the page…")
                    } else if (textPreview != null) {
                        TextPreviewBody(textPreview!!)
                    } else {
                        ViewerLoading("Downloading the document…")
                    }
                }
                capability == "video" && (localFile != null || streamTarget != null) -> VideoPlayback(
                    source = playbackSource(localFile, streamTarget),
                    name = target.name,
                    startPosition = mediaPosition,
                    onPosition = {
                        mediaPosition = it
                        mediaPositions.edit().putInt(positionKey, it).apply()
                    },
                    onError = { problem = it },
                )
                capability == "audio" && (localFile != null || streamTarget != null) -> AudioPlayback(
                    source = playbackSource(localFile, streamTarget),
                    name = target.name,
                    startPosition = mediaPosition,
                    onPosition = {
                        mediaPosition = it
                        mediaPositions.edit().putInt(positionKey, it).apply()
                    },
                    onError = { problem = it },
                )
            }
            if (loading && capability == "image" && image != null) {
                Text(
                    "Preparing detail…",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Muted,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 18.dp)
                        .clip(RoundedCornerShape(DocRadii.pill))
                        .background(DocColors.Elevated.copy(alpha = 0.94f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            } else if (detailUnavailable && capability == "image" && image != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                        .clip(RoundedCornerShape(DocRadii.pill))
                        .background(DocColors.Elevated.copy(alpha = 0.94f))
                        .padding(start = 12.dp, end = 4.dp),
                ) {
                    Text(
                        "Smaller PC preview",
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Muted,
                    )
                    ViewerDetailRetry(onClick = { retryDetail() })
                }
            }
        }

        if (capability == "pdf" && pdfPageCount > 0) {
            val count = pdfPageCount
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QuietButton(
                    "Previous",
                    enabled = pdfPageIndex > 0 && !pageLoading,
                    onClick = { pdfPageIndex = (pdfPageIndex - 1).coerceAtLeast(0) },
                )
                Text(
                    "Page ${pdfPageIndex + 1} of $count",
                    style = MaterialTheme.typography.labelLarge,
                    color = DocColors.Foreground,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
                QuietButton(
                    "Next",
                    enabled = pdfPageIndex < count - 1 && !pageLoading,
                    onClick = { pdfPageIndex = (pdfPageIndex + 1).coerceAtMost(count - 1) },
                )
            }
        } else if (capability == "image" && target.imageSequence.size > 1 && target.imageSequenceIndex in target.imageSequence.indices) {
            val count = target.imageSequence.size
            val index = target.imageSequenceIndex
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(
                    DocIconKind.Back,
                    "Previous image",
                    enabled = index > 0,
                    onClick = { openImageAt(index - 1) },
                )
                Text(
                    "${index + 1} of $count in this view",
                    style = MaterialTheme.typography.labelLarge,
                    color = DocColors.Foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
                IconAction(
                    DocIconKind.Chevron,
                    "Next image",
                    enabled = index < count - 1,
                    onClick = { openImageAt(index + 1) },
                )
            }
        } else {
            Spacer(Modifier.height(10.dp))
        }
    }
}
