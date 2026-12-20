package com.docworkspace.app.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.docworkspace.app.core.Capabilities
import com.docworkspace.app.core.DocState
import com.docworkspace.app.core.DocumentStateResolver
import com.docworkspace.app.core.EditorHistory
import com.docworkspace.app.core.EditorTools
import com.docworkspace.app.core.JsonIssue
import com.docworkspace.app.core.JsonSpan
import com.docworkspace.app.core.JsonTokenKind
import com.docworkspace.app.core.LivePollTiming
import com.docworkspace.app.core.TextEdit
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.Repository
import com.docworkspace.app.net.HostFailure
import com.docworkspace.app.net.VersionContentDto
import com.docworkspace.app.net.VersionDto
import com.docworkspace.app.sync.SyncEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val LARGE_DOC_CHARS = 200_000
private const val SAVEABLE_TEXT_CHARS = 200_000
private const val HISTORY_LIMIT = 50
private const val HISTORY_LIMIT_LARGE = 6

/**
 * A TextFieldValue saved only when it is small enough for Android's saved-state
 * transaction. Large documents are recovered from the journal instead, so the
 * editor cannot crash the activity with a multi-megabyte Bundle.
 */
private val EditorFieldSaver = mapSaver(
    save = { value ->
        mapOf(
            "text" to if (value.text.length <= SAVEABLE_TEXT_CHARS) value.text else "",
            "start" to value.selection.start,
            "end" to value.selection.end,
        )
    },
    restore = { values ->
        val text = values["text"] as? String ?: ""
        TextFieldValue(
            text = text,
            selection = TextRange(
                (values["start"] as? Int ?: 0).coerceIn(0, text.length),
                (values["end"] as? Int ?: 0).coerceIn(0, text.length),
            ),
        )
    },
)

/** The saved baseline stays small; large documents re-establish it from disk. */
private val BaselineSaver = mapSaver(
    save = { text -> mapOf("text" to if (text.length <= SAVEABLE_TEXT_CHARS) text else "") },
    restore = { values -> values["text"] as? String ?: "" },
)

private data class SaveVisual(val label: String, val tone: Tone)

/**
 * One document, opened as a workspace rather than a form. The text buffer owns
 * selection and composition; the durable journal owns bytes; the sync state
 * machine owns the claim about Windows. Those three facts are deliberately
 * separate, so a background sync cannot rewrite what a person is typing.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun EditorScreen(controller: AppController, target: EditTarget) {
    val repo = controller.repo
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val capability = remember(target.fileId, target.capability) {
        Capabilities.resolve(target.capability, target.name)
    }
    var field by rememberSaveable(target.fileId, stateSaver = EditorFieldSaver) {
        mutableStateOf(TextFieldValue(""))
    }
    var baseline by rememberSaveable(target.fileId, stateSaver = BaselineSaver) {
        mutableStateOf("")
    }
    var preferredLineEnding by rememberSaveable(target.fileId) { mutableStateOf("\n") }
    var baseRev by remember(target.fileId) { mutableStateOf(0L) }
    var state by remember(target.fileId) { mutableStateOf(DocState.REMOTE) }
    var permissionEditable by remember(target.fileId) { mutableStateOf(target.editable) }
    var loading by remember(target.fileId) { mutableStateOf(true) }
    var missing by remember(target.fileId) { mutableStateOf(false) }
    var busy by remember(target.fileId) { mutableStateOf(false) }
    var saving by remember(target.fileId) { mutableStateOf(false) }
    var savedAt by remember(target.fileId) { mutableStateOf<Long?>(null) }
    var confirmRevert by remember { mutableStateOf(false) }
    var findOpen by rememberSaveable(target.fileId) { mutableStateOf(false) }
    var findQuery by rememberSaveable(target.fileId) { mutableStateOf("") }
    var replaceQuery by rememberSaveable(target.fileId) { mutableStateOf("") }
    var findIndex by rememberSaveable(target.fileId) { mutableStateOf(0) }
    var matchCase by rememberSaveable(target.fileId) { mutableStateOf(false) }
    var previewing by rememberSaveable(target.fileId) { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var editorFocused by remember { mutableStateOf(false) }
    var jsonIssue by remember(target.fileId) { mutableStateOf<JsonIssue?>(null) }
    var jsonChecked by remember(target.fileId) { mutableStateOf(false) }
    var jsonSpans by remember(target.fileId) { mutableStateOf(emptyList<JsonSpan>()) }
    var formatting by remember(target.fileId) { mutableStateOf(false) }
    var replaceNote by remember { mutableStateOf<String?>(null) }
    var counts by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var cursorPosition by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var viewportHeight by remember { mutableStateOf(0) }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var showVersions by remember(target.fileId) { mutableStateOf(false) }
    var documentSize by remember(target.fileId) { mutableStateOf(0L) }
    var versions by remember(target.fileId) { mutableStateOf<List<VersionDto>?>(null) }
    var snapshotMaxBytes by remember(target.fileId) { mutableStateOf(0L) }
    var versionsError by remember(target.fileId) { mutableStateOf<String?>(null) }
    var versionPreview by remember(target.fileId) { mutableStateOf<VersionContentDto?>(null) }
    var versionPreviewFor by remember(target.fileId) { mutableStateOf("") }
    var versionMessage by remember(target.fileId) { mutableStateOf<String?>(null) }
    var versionBusy by remember(target.fileId) { mutableStateOf("") }
    var restoreVersionTarget by remember(target.fileId) { mutableStateOf<VersionDto?>(null) }
    var restoreOpIds by remember(target.fileId) { mutableStateOf(emptyMap<String, String>()) }

    val history = remember(target.fileId) { EditorHistory(limit = HISTORY_LIMIT) }
    val focusRequester = remember { FocusRequester() }
    val sheetInteraction = remember { MutableInteractionSource() }
    val scrollState = rememberScrollState()
    val imeVisible = WindowInsets.isImeVisible
    val canPreview = capability == "markdown"
    val isJson = capability == "json"
    val oversized = field.text.length.toLong() > Capabilities.MAX_EDITABLE_BYTES
    val editable = permissionEditable && Capabilities.isText(capability) &&
        !oversized && state != DocState.DELETED
    val dirty = field.text != baseline

    fun haptic(kind: HapticFeedbackType = HapticFeedbackType.TextHandleMove) {
        haptics.performHapticFeedback(kind)
    }

    fun rememberSelection() {
        controller.rememberEditorSelection(target.fileId, field.selection.start, field.selection.end)
    }

    /** Adopts disk/PC content without throwing away a usable caret. */
    fun adopt(content: String, saved: Pair<Int, Int>?) {
        val start = (saved?.first ?: field.selection.start).coerceIn(0, content.length)
        val end = (saved?.second ?: field.selection.end).coerceIn(start, content.length)
        field = TextFieldValue(content, TextRange(start, end))
        baseline = content
        preferredLineEnding = EditorTools.preferredLineEnding(content)
        rememberSelection()
    }

    suspend fun load(): Repository.DocSnapshot {
        val snapshot = withContext(Dispatchers.IO) {
            repo.openDocument(target.fileId, target.name, target.editable)
        }
        missing = snapshot.content == null
        documentSize = withContext(Dispatchers.IO) { repo.cached(target.fileId)?.size ?: 0L }
        if (snapshot.content != null && (field.text.isEmpty() || field.text == baseline)) {
            val saved = controller.editorSelection(target.fileId)
            adopt(snapshot.content, saved)
        }
        baseRev = snapshot.baseRev
        state = snapshot.state
        permissionEditable = snapshot.editable
        loading = false
        return snapshot
    }

    suspend fun refreshState() {
        state = withContext(Dispatchers.IO) { repo.stateFor(target.fileId) }
    }

    LaunchedEffect(target.fileId) {
        val snapshot = load()
        // Only a clean, draft-free document may take bytes from the PC. If a
        // local draft exists, the person's text wins until they send or revert.
        if (snapshot.content != null && !snapshot.hasDraft && field.text == baseline) {
            val pulled = withContext(Dispatchers.IO) { repo.refreshDocument(target.fileId) }
            if (pulled && field.text == baseline) load()
        }
    }

    LaunchedEffect(controller.lastSyncedAt) {
        if (controller.lastSyncedAt != null) refreshState()
    }

    // An open document is a live workspace surface, not a snapshot the person
    // must remember to refresh. The root's tiny long-poll is the wakeup;
    // document metadata/bytes are pulled only after that fingerprint changes.
    // Older hosts ignore the wait parameters and answer immediately, so the
    // pacing guard below preserves the previous 2.5 second fallback instead of
    // spinning. Drafts and queued edits are still protected by refreshDocument,
    // and real divergence still becomes a conflict instead of an overwrite.
    LaunchedEffect(target.fileId, controller.connected) {
        if (!controller.connected) return@LaunchedEffect
        var fingerprint = ""
        var unavailableReported = false
        var waitFailures = 0
        while (true) {
            if (!controller.connected || loading || busy) {
                delay(500)
                continue
            }
            val started = System.nanoTime()
            val indexState = withContext(Dispatchers.IO) {
                repo.liveIndexState(target.rootId, since = fingerprint, waitMs = LivePollTiming.WAIT_MS)
            }
            if (indexState == null) {
                waitFailures += 1
                if (!unavailableReported) {
                    unavailableReported = true
                    controller.reverifyConnectionAfterDataFailure()
                }
                delay(LivePollTiming.failureDelayMs(waitFailures))
                continue
            }
            waitFailures = 0
            unavailableReported = false
            val hadBaseline = fingerprint.isNotEmpty()
            val changed = hadBaseline && indexState.fingerprint != fingerprint
            fingerprint = indexState.fingerprint
            if (changed) {
                val refresh = withContext(Dispatchers.IO) {
                    repo.refreshDocumentDetailed(target.fileId, foregroundLive = true)
                }
                // Refreshing state is cheap and also surfaces deletion: a removed
                // document is not an "update", but the open editor must stop
                // presenting it as a normal live file.
                refreshState()
                if (refresh == Repository.DocumentRefresh.UPDATED && field.text == baseline) {
                    load()
                    controller.showTransient("Updated from your PC", Tone.INFO)
                }
                continue
            }
            if (!hadBaseline) continue
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            delay(LivePollTiming.unchangedDelayMs(elapsedMs, fallbackMs = 2_500))
        }
    }

    // Local journal save starts immediately after the change. There is no
    // deliberate quiet window in which visible text exists only in memory:
    // atomic replacement means even a kill during the write leaves the prior
    // complete journal rather than a truncated one. If a newer keystroke
    // cancels this effect before its write starts, nothing is lost: the newer
    // effect carries the newer bytes. Once a blocking write starts it is allowed
    // to finish, so cancellation cannot cut a journal file in half.
    LaunchedEffect(field.text, loading, editable) {
        if (loading || !editable) return@LaunchedEffect
        if (field.text == baseline) return@LaunchedEffect
        val pending = field.text
        saving = true
        try {
            withContext(Dispatchers.IO) {
                repo.saveDraft(target.fileId, baseRev, pending)
            }
            if (field.text == pending) {
                baseline = pending
                savedAt = System.currentTimeMillis()
                state = withContext(Dispatchers.IO) { repo.stateFor(target.fileId) }
                controller.scheduleDraftAutosync(target.fileId)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The bytes remain visibly unsaved instead of silently pretending
            // the journal write succeeded. The next keystroke or lifecycle
            // flush tries again.
        } finally {
            saving = false
        }
    }

    // Selection and counts are persisted without blocking typing. Counts and
    // line/column are computed off the UI thread after a short idle period.
    LaunchedEffect(field.selection, field.text, loading) {
        // The empty initial buffer must not overwrite the caret saved by the
        // previous session before `load()` has a chance to restore it.
        if (loading) return@LaunchedEffect
        rememberSelection()
        delay(200)
        val text = field.text
        val cursor = field.selection.end.coerceIn(0, text.length)
        val computed = withContext(Dispatchers.Default) {
            Triple(
                EditorTools.wordCount(text),
                EditorTools.characterCount(text),
                EditorTools.lineColumn(text, cursor),
            )
        }
        counts = computed.first to computed.second
        cursorPosition = computed.third
    }

    // JSON validation never blocks editing: invalid is a normal intermediate
    // state, and the user keeps typing while the message updates.
    LaunchedEffect(field.text, isJson) {
        if (!isJson) return@LaunchedEffect
        jsonChecked = false
        delay(300)
        val issue = withContext(Dispatchers.Default) { EditorTools.validateJson(field.text) }
        jsonIssue = issue
        jsonChecked = true
    }

    LaunchedEffect(field.text, isJson) {
        if (!isJson || field.text.length > LARGE_DOC_CHARS) {
            jsonSpans = emptyList()
            return@LaunchedEffect
        }
        delay(120)
        jsonSpans = withContext(Dispatchers.Default) { EditorTools.jsonSpans(field.text) }
    }

    // Keep the caret in the visible part of the editor when the keyboard opens
    // or when a newline/selection moves it below the fold.
    // Keep the caret inside the visible slit the keyboard leaves. The manual
    // scroll arithmetic this replaces measured the caret in text-layout
    // coordinates but spent it as scroll-container coordinates — close enough
    // in portrait, fatally wrong in the landscape slit, where verification
    // watched the cursor type itself behind the keyboard. BringIntoView is
    // the primitive built for exactly this: the field asks its scrollable
    // ancestors to make the caret rectangle visible, and every offset in
    // between is handled by the framework instead of by constants.
    val caretRequester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    LaunchedEffect(field.selection.end, textLayout, imeVisible, editorFocused) {
        if (!editable || previewing || !editorFocused) return@LaunchedEffect
        val layout = textLayout ?: return@LaunchedEffect
        val rect = runCatching {
            layout.getCursorRect(field.selection.end.coerceIn(0, field.text.length))
        }.getOrNull() ?: return@LaunchedEffect
        caretRequester.bringIntoView(rect)
    }

    val currentText by rememberUpdatedState(field.text)
    val currentBaseline by rememberUpdatedState(baseline)
    val currentBaseRev by rememberUpdatedState(baseRev)
    val currentEditable by rememberUpdatedState(editable)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, target.fileId) {
        fun flush() {
            if (currentEditable && currentText != currentBaseline) {
                controller.persistDraftInBackground(target.fileId, currentBaseRev, currentText)
            }
            rememberSelection()
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) flush()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            flush()
        }
    }

    fun limitFor(text: String): Int =
        if (text.length > LARGE_DOC_CHARS) HISTORY_LIMIT_LARGE else HISTORY_LIMIT

    fun applyEdit(edit: TextEdit) {
        if (!editable) return
        history.resize(limitFor(field.text))
        history.record(
            text = field.text,
            start = field.selection.start,
            end = field.selection.end,
            now = SystemClock.uptimeMillis(),
        )
        val newlineAdjusted = EditorTools.normalizeInsertedLineEndings(
            beforeText = field.text,
            afterText = edit.text,
            selectionStart = edit.selectionStart,
            selectionEnd = edit.selectionEnd,
            newline = preferredLineEnding,
        )
        val start = newlineAdjusted.selectionStart.coerceIn(0, newlineAdjusted.text.length)
        val end = newlineAdjusted.selectionEnd.coerceIn(start, newlineAdjusted.text.length)
        field = TextFieldValue(newlineAdjusted.text, TextRange(start, end))
        previewing = false
    }

    fun onFieldChange(next: TextFieldValue) {
        if (next.text != field.text) {
            history.resize(limitFor(field.text))
            history.record(
                text = field.text,
                start = field.selection.start,
                end = field.selection.end,
                now = SystemClock.uptimeMillis(),
            )
        }
        val newlineAdjusted = EditorTools.normalizeInsertedLineEndings(
            beforeText = field.text,
            afterText = next.text,
            selectionStart = next.selection.start,
            selectionEnd = next.selection.end,
            newline = preferredLineEnding,
        )
        field = if (
            newlineAdjusted.text == next.text &&
            newlineAdjusted.selectionStart == next.selection.start &&
            newlineAdjusted.selectionEnd == next.selection.end
        ) {
            next
        } else {
            next.copy(
                text = newlineAdjusted.text,
                selection = TextRange(newlineAdjusted.selectionStart, newlineAdjusted.selectionEnd),
            )
        }
    }

    fun undo() {
        val restored = history.undo(field.text, field.selection.start, field.selection.end) ?: return
        val start = restored.selectionStart.coerceIn(0, restored.text.length)
        val end = restored.selectionEnd.coerceIn(start, restored.text.length)
        field = TextFieldValue(restored.text, TextRange(start, end))
        previewing = false
        haptic()
    }

    fun redo() {
        val restored = history.redo(field.text, field.selection.start, field.selection.end) ?: return
        val start = restored.selectionStart.coerceIn(0, restored.text.length)
        val end = restored.selectionEnd.coerceIn(start, restored.text.length)
        field = TextFieldValue(restored.text, TextRange(start, end))
        previewing = false
        haptic()
    }

    fun selectAll() {
        field = field.copy(selection = TextRange(0, field.text.length))
        previewing = false
        runCatching { focusRequester.requestFocus() }
        haptic()
    }

    fun saveDraftNow() {
        if (busy || !editable) return
        val snapshot = field.text
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) { repo.saveDraft(target.fileId, baseRev, snapshot) }
            baseline = snapshot
            savedAt = System.currentTimeMillis()
            refreshState()
            busy = false
            haptic()
        }
    }

    /**
     * Push one exact snapshot. The draft journal stays authoritative while the
     * network round trip is in flight; newer typing is rebased after the host's
     * answer rather than editing the frozen operation.
     */
    suspend fun performSend(snapshot: String): SyncEngine.Report {
        val report = withContext(Dispatchers.IO) {
            repo.saveDraftAndQueue(target.fileId, baseRev, snapshot)
        }
        baseline = snapshot
        val cached = withContext(Dispatchers.IO) { repo.cached(target.fileId) }
        if (cached != null) baseRev = cached.rev
        // If typing continued while the operation was in flight, the newer
        // text must be based on the revision Windows just committed.
        if (field.text != snapshot) {
            withContext(Dispatchers.IO) { repo.saveDraft(target.fileId, baseRev, field.text) }
        }
        if (report.applied > 0) {
            // This timestamp is user-facing proof of the Windows commit.
            // Reusing the earlier local-autosave time would backdate the
            // moment the original file was actually saved.
            savedAt = System.currentTimeMillis()
        }
        refreshState()
        return report
    }

    fun send() {
        if (busy || !editable) return
        val snapshot = field.text
        busy = true
        scope.launch {
            val report = try {
                performSend(snapshot)
            } finally {
                busy = false
            }
            if (report.conflicts > 0) {
                haptic(HapticFeedbackType.LongPress)
                controller.setNotice(
                    "Conflict needs your decision",
                    "Windows now has a different version. Your phone version is safe, and both sides were kept. Review the conflict before sending again.",
                    Tone.WARNING,
                    actionLabel = "Review conflict",
                    action = { controller.selectTab(Tab.CONFLICTS) },
                )
            } else if (report.failed > 0) {
                haptic(HapticFeedbackType.LongPress)
                controller.setNotice(
                    "Sync needs attention",
                    report.message ?: "The edit is still saved on this phone.",
                    Tone.DANGER,
                )
            } else if (report.applied > 0) {
                haptic()
            }
        }
    }

    fun revertDraft() {
        if (busy) return
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) { repo.discardDraft(target.fileId) }
            withContext(Dispatchers.IO) { repo.refreshDocument(target.fileId) }
            val snapshot = withContext(Dispatchers.IO) {
                repo.openDocument(target.fileId, target.name, target.editable)
            }
            val text = snapshot.content ?: ""
            field = TextFieldValue(text, TextRange(0, 0))
            baseline = text
            baseRev = snapshot.baseRev
            state = snapshot.state
            savedAt = null
            history.reset()
            findOpen = false
            previewing = false
            busy = false
            haptic()
            controller.setNotice(
                "Draft discarded",
                "The copy from this phone or your Windows PC is back. Nothing was removed from Windows.",
                Tone.INFO,
            )
        }
    }

    fun openVersions() {
        showVersions = true
        // History is host state, not a constant. Every opening checks it again
        // so a restore or another device's save cannot be hidden by stale rows.
        versions = null
        versionsError = null
        versionMessage = null
        versionPreview = null
        versionPreviewFor = ""
        scope.launch {
            val historyResult = withContext(Dispatchers.IO) { repo.versions(target.fileId) }
            historyResult.onSuccess {
                versions = it.versions
                snapshotMaxBytes = it.snapshotMaxBytes
            }.onFailure {
                versions = emptyList()
                versionsError = HostFailure.from(it).detail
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
        versionBusy = "preview:${version.versionId}"
        versionMessage = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.versionContent(version.versionId) }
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
            versionBusy = ""
        }
    }

    fun beginVersionRestore(version: VersionDto) {
        if (!restoreOpIds.containsKey(version.versionId)) {
            restoreOpIds = restoreOpIds + (version.versionId to UUID.randomUUID().toString())
        }
        restoreVersionTarget = version
    }

    fun restoreVersion(version: VersionDto) {
        if (versionBusy.isNotEmpty()) return
        val opId = restoreOpIds[version.versionId] ?: UUID.randomUUID().toString().also {
            restoreOpIds = restoreOpIds + (version.versionId to it)
        }
        versionBusy = "restore:${version.versionId}"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.restoreVersion(target.fileId, version.versionId, opId)
            }
            versionBusy = ""
            result.onSuccess { outcome ->
                when (outcome.status) {
                    "APPLIED" -> {
                        restoreOpIds = restoreOpIds - version.versionId
                        showVersions = false
                        refreshState()
                        if (field.text == baseline && !DocumentStateResolver.mayNeedHostAction(state)) {
                            // The live watcher may already have pulled the restored
                            // revision before this answer returns. Reload a clean
                            // editor whether or not this call was the one that
                            // downloaded it; otherwise the screen can keep showing
                            // the pre-restore bytes it just replaced on the PC.
                            withContext(Dispatchers.IO) { repo.refreshDocument(target.fileId) }
                            load()
                            controller.showTransient(
                                "${target.name} restored as revision ${outcome.newRev}",
                                Tone.SUCCESS,
                            )
                        } else {
                            controller.setNotice(
                                "Version restored on Windows",
                                "The text currently open on this phone was kept. If it no longer matches the restored PC revision, DocWorkspace will protect it as a conflict instead of overwriting it.",
                                Tone.INFO,
                            )
                        }
                    }
                    "UNKNOWN" -> controller.setNotice(
                        "Restore needs checking",
                        outcome.detail ?: "The PC cannot prove whether the restore finished. Check the document before trying again.",
                        Tone.WARNING,
                    )
                    else -> controller.setNotice(
                        "Not restored",
                        outcome.detail ?: outcome.error ?: "The PC refused the restore. Nothing was overwritten.",
                        Tone.WARNING,
                    )
                }
            }.onFailure {
                controller.setNotice("Not restored", HostFailure.from(it).detail, Tone.DANGER)
            }
        }
    }

    fun closeEditor() {
        if (editable && field.text != baseline) {
            controller.persistDraftInBackground(target.fileId, baseRev, field.text)
        }
        rememberSelection()
        controller.closeEditor()
    }

    fun closeFind() {
        findOpen = false
        findQuery = ""
        replaceQuery = ""
        findIndex = 0
        focusManager.clearFocus()
    }

    fun toggleFind() {
        if (findOpen) {
            closeFind()
            return
        }
        val selected = field.text.substring(field.selection.min, field.selection.max)
        if (selected.isNotBlank() && !selected.contains('\n')) findQuery = selected
        findOpen = true
    }

    fun applyMarkdown(edit: TextEdit) {
        applyEdit(edit)
        runCatching { focusRequester.requestFocus() }
        haptic()
    }

    fun formatJson() {
        if (!editable || formatting) return
        formatting = true
        scope.launch {
            val result = withContext(Dispatchers.Default) { EditorTools.formatJson(field.text) }
            formatting = false
            val formatted = result.formatted
            if (formatted == null) {
                jsonIssue = result.issue
                jsonChecked = true
                haptic(HapticFeedbackType.LongPress)
            } else {
                applyEdit(TextEdit(formatted, 0, 0))
                jsonIssue = null
                jsonChecked = true
                haptic()
            }
        }
    }

    BackHandler {
        when {
            findOpen -> closeFind()
            previewing -> previewing = false
            else -> closeEditor()
        }
    }

    val matches = remember(field.text, findQuery, matchCase) {
        EditorTools.findMatches(field.text, findQuery, matchCase)
    }
    val matchCursor = if (matches.isEmpty()) 0 else findIndex.coerceIn(0, matches.size - 1)

    fun selectMatch(index: Int) {
        if (matches.isEmpty()) return
        val safe = ((index % matches.size) + matches.size) % matches.size
        findIndex = safe
        val match = matches[safe]
        field = field.copy(selection = TextRange(match.first, match.last + 1))
    }

    // Opening find selects the first match, but subsequent edits do not yank the
    // caret back to an old position.
    LaunchedEffect(findOpen, findQuery, matchCase) {
        if (!findOpen || findQuery.isEmpty() || matches.isEmpty()) return@LaunchedEffect
        findIndex = 0
        val first = matches.first()
        field = field.copy(selection = TextRange(first.first, first.last + 1))
    }

    fun replaceCurrent() {
        if (matches.isEmpty()) return
        val match = matches[matchCursor]
        val before = field.text
        val edit = EditorTools.replace(before, match, replaceQuery)
        applyEdit(edit)
        replaceNote = "Replaced 1"
        haptic()
    }

    fun replaceEveryMatch() {
        if (findQuery.isEmpty()) return
        val result = EditorTools.replaceAll(field.text, findQuery, replaceQuery, matchCase)
        if (result.replacements == 0) {
            replaceNote = "No matches"
            return
        }
        applyEdit(TextEdit(result.text, result.selectionStart, result.selectionEnd))
        findIndex = 0
        replaceNote = "${result.replacements} replaced"
        haptic()
    }

    LaunchedEffect(replaceNote) {
        if (replaceNote == null) return@LaunchedEffect
        delay(1_800)
        replaceNote = null
    }

    LaunchedEffect(previewing) {
        if (previewing) focusManager.clearFocus()
    }

    val saveVisual = saveVisual(editable, saving, dirty, state, controller.connection)
    val hostName = controller.host?.name ?: "your Windows PC"
    val folder = target.relPath.substringBeforeLast('/', "").trim('/')
    val location = if (folder.isBlank()) "Shared on $hostName" else "$folder · $hostName"

    Column(
        Modifier
            .fillMaxSize()
            .background(DocColors.Background)
            .safeDrawingPadding()
            .imePadding()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val ctrl = event.isCtrlPressed || event.isMetaPressed
                when {
                    ctrl && event.key == Key.S -> {
                        saveDraftNow()
                        true
                    }

                    ctrl && event.key == Key.F -> {
                        toggleFind()
                        true
                    }

                    ctrl && event.key == Key.Z && editorFocused -> {
                        if (event.isShiftPressed) redo() else undo()
                        true
                    }

                    ctrl && event.key == Key.Y && editorFocused -> {
                        redo()
                        true
                    }

                    ctrl && event.key == Key.A && editorFocused -> {
                        selectAll()
                        true
                    }

                    event.key == Key.Escape && (findOpen || previewing) -> {
                        if (findOpen) closeFind() else previewing = false
                        true
                    }

                    else -> false
                }
            },
    ) {
        val stackedHeader = LocalConfiguration.current.fontScale >= 1.3f
        // Landscape with the keyboard open leaves a slit of screen. The
        // audit measured zero visible document text in that state: chrome
        // that is merely expensive in portrait is fatal in landscape. While
        // the keyboard is open in landscape the editor drops every row it
        // can — location, tool strips — because the alternative is not
        // seeing what you type.
        val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val condensed = imeVisible && landscape
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = 4.dp,
                    end = 4.dp,
                    top = if (condensed) 0.dp else 4.dp,
                    bottom = if (condensed) 0.dp else 2.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(
                icon = DocIconKind.Back,
                label = "Close editor",
                onClick = { closeEditor() },
            )
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        breakingName(target.name),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = DocSerif,
                            fontSize = 17.sp,
                            lineHeight = 22.sp,
                        ),
                        color = DocColors.Foreground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (dirty) {
                        Spacer(Modifier.width(5.dp))
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(DocColors.Warning),
                        )
                    }
                }
                if (!condensed) {
                    Text(
                        breakingName(location),
                        style = MaterialTheme.typography.labelSmall,
                        color = DocColors.Faint,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!stackedHeader) {
                EditorSaveBadge(saveVisual)
            }
            IconAction(
                icon = DocIconKind.More,
                label = "Document actions",
                onClick = { showMore = true },
            )
            Box {
                DropdownMenu(
                    expanded = showMore,
                    onDismissRequest = { showMore = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Save on this phone") },
                        enabled = editable && (dirty || state != DocState.RECONCILED_WITH_HOST),
                        onClick = {
                            showMore = false
                            saveDraftNow()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(if (busy) "Sending…" else "Send to Windows") },
                        // Same rule as the footer action: enabled only where
                        // the automatic model will not act. An active send
                        // beside a fully synced document claims there is
                        // something left to do when there is not — the exact
                        // confusion the audit measured.
                        enabled = editable && !busy && (
                            state == DocState.UNKNOWN_OUTCOME ||
                                state == DocState.ATTENTION_REQUIRED ||
                                state == DocState.RECOVERY_REQUIRED ||
                                (state == DocState.PAUSED && dirty)
                            ),
                        onClick = {
                            showMore = false
                            send()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Version history") },
                        onClick = {
                            showMore = false
                            openVersions()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Select all") },
                        enabled = field.text.isNotEmpty(),
                        onClick = {
                            showMore = false
                            selectAll()
                        },
                    )
                    if (canPreview) {
                        DropdownMenuItem(
                            text = { Text("Insert heading") },
                            enabled = editable && !previewing,
                            onClick = {
                                showMore = false
                                applyMarkdown(EditorTools.toggleHeading(field.text, field.selection.min, field.selection.max))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Bullet list") },
                            enabled = editable && !previewing,
                            onClick = {
                                showMore = false
                                applyMarkdown(
                                    EditorTools.toggleLinePrefix(
                                        field.text,
                                        field.selection.min,
                                        field.selection.max,
                                        "- ",
                                    ),
                                )
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Code block") },
                            enabled = editable && !previewing,
                            onClick = {
                                showMore = false
                                applyMarkdown(
                                    EditorTools.insertCodeBlock(
                                        field.text,
                                        field.selection.min,
                                        field.selection.max,
                                    ),
                                )
                            },
                        )
                    }
                    if (isJson) {
                        DropdownMenuItem(
                            text = { Text(if (formatting) "Formatting…" else "Format JSON") },
                            enabled = editable && !formatting,
                            onClick = {
                                showMore = false
                                formatJson()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Revert to the Windows copy", color = DocColors.Danger) },
                        enabled = editable && !busy,
                        onClick = {
                            showMore = false
                            confirmRevert = true
                        },
                    )
                }
            }
        }
        if (stackedHeader) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 50.dp, end = 8.dp, bottom = 4.dp),
            ) {
                EditorSaveBadge(saveVisual)
            }
        }
        DividerLine()

        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = DocColors.Accent)
            }
            return@Column
        }

        if (missing) {
            Box(Modifier.padding(16.dp)) {
                Banner(
                    title = "Not on this phone",
                    body = "This document has no local copy yet. Download it from Files while your Windows PC is reachable.",
                    tone = Tone.WARNING,
                    actionLabel = "Back to Files",
                    onAction = { controller.closeEditor() },
                )
            }
            return@Column
        }

        if (state == DocState.DELETED) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Banner(
                    title = "Removed on the PC",
                    body = "Windows no longer has this file. Your local copy is kept until you delete it, and it is not treated as current.",
                    tone = Tone.WARNING,
                )
            }
        }

        if (state == DocState.CONFLICT) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Banner(
                    title = "Another version is waiting",
                    body = "Your draft is safe here. Decide which version continues before sending again.",
                    tone = Tone.WARNING,
                    actionLabel = "Review conflict",
                    onAction = {
                        if (editable && field.text != baseline) {
                            controller.persistDraftInBackground(target.fileId, baseRev, field.text)
                        }
                        controller.selectTab(Tab.CONFLICTS)
                    },
                )
            }
        }

        if (oversized) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Banner(
                    title = "Too large to edit here",
                    body = "The editor shows this read-only so typing stays responsive. Open it on Windows to change it.",
                    tone = Tone.INFO,
                )
            }
        } else if (!permissionEditable) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Banner(
                    title = "Read only",
                    body = "Windows approved this resource for viewing. Edits cannot be sent from this phone.",
                    tone = Tone.INFO,
                )
            }
        } else if (!Capabilities.isText(capability)) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Banner(
                    title = "Not a text document",
                    body = "This format opens in another app. The verified copy on this phone stays available from Files.",
                    tone = Tone.INFO,
                )
            }
        }

        if (isJson && editable && !previewing) {
            JsonStatusLine(
                issue = jsonIssue,
                checked = jsonChecked,
                empty = field.text.isBlank(),
            )
        }

        if (!condensed && (Capabilities.isText(capability) || canPreview)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(DocColors.Subtle)
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconAction(
                        icon = DocIconKind.Undo,
                        label = "Undo",
                        enabled = editable && history.canUndo && !busy,
                        onClick = { undo() },
                    )
                    EditorToolDivider()
                    IconAction(
                        icon = DocIconKind.Redo,
                        label = "Redo",
                        enabled = editable && history.canRedo && !busy,
                        onClick = { redo() },
                    )
                    EditorToolDivider()
                    IconAction(
                        icon = DocIconKind.Search,
                        label = if (findOpen) "Close find and replace" else "Find and replace",
                        enabled = !previewing,
                        tint = if (findOpen) DocColors.Accent else null,
                        onClick = { toggleFind() },
                    )
                }
                if (canPreview) {
                    Spacer(Modifier.width(8.dp))
                    MarkdownModeToggle(previewing) {
                        previewing = it
                        haptic()
                    }
                }
                Spacer(Modifier.weight(1f))
            }
        }

        if (findOpen) {
            FindReplacePanel(
                query = findQuery,
                onQuery = {
                    findQuery = it
                    findIndex = 0
                },
                replacement = replaceQuery,
                onReplacement = { replaceQuery = it },
                matchCase = matchCase,
                onMatchCase = {
                    matchCase = it
                    findIndex = 0
                },
                count = matches.size,
                index = matchCursor,
                note = replaceNote,
                onPrevious = { selectMatch(matchCursor - 1) },
                onNext = { selectMatch(matchCursor + 1) },
                onReplace = { replaceCurrent() },
                onReplaceAll = { replaceEveryMatch() },
                canReplace = editable,
                onClose = { closeFind() },
            )
        }

        if (!condensed && canPreview && editable && !previewing) {
            MarkdownTools(
                onHeading = {
                    applyMarkdown(EditorTools.toggleHeading(field.text, field.selection.min, field.selection.max))
                },
                onList = {
                    applyMarkdown(
                        EditorTools.toggleLinePrefix(
                            field.text,
                            field.selection.min,
                            field.selection.max,
                            "- ",
                        ),
                    )
                },
                onLink = {
                    applyMarkdown(
                        EditorTools.insertLink(field.text, field.selection.min, field.selection.max),
                    )
                },
                onCode = {
                    applyMarkdown(
                        EditorTools.insertCodeBlock(field.text, field.selection.min, field.selection.max),
                    )
                },
            )
        }

        if (canPreview && !previewing && !field.selection.collapsed && editable) {
            SelectionTools(
                onBold = {
                    applyMarkdown(
                        EditorTools.toggleInline(field.text, field.selection.min, field.selection.max, "**"),
                    )
                },
                onItalic = {
                    applyMarkdown(
                        EditorTools.toggleInline(field.text, field.selection.min, field.selection.max, "*"),
                    )
                },
                onCode = {
                    applyMarkdown(
                        EditorTools.toggleInline(field.text, field.selection.min, field.selection.max, "`"),
                    )
                },
                onLink = {
                    applyMarkdown(
                        EditorTools.insertLink(field.text, field.selection.min, field.selection.max),
                    )
                },
            )
        }

        val sheetMinHeight = with(LocalDensity.current) {
            (viewportHeight.toDp() - 22.dp).coerceAtLeast(320.dp)
        }
        val compactCanvas = DocLayout.current.isCompact
        val canvasHorizontalPadding = if (compactCanvas) 0.dp else 12.dp
        val sheetShape = RoundedCornerShape(if (compactCanvas) 0.dp else 10.dp)
        val sheetPadding = if (compactCanvas) 20.dp else 24.dp
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { viewportHeight = it.height },
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = canvasHorizontalPadding, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    // A writing measure, not a window width: past roughly 70
                    // characters the eye loses the line start on return. The
                    // audit measured 102–108 in landscape — unreadable. The
                    // column caps at a writer's measure and centres.
                    Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = sheetMinHeight)
                            .clip(sheetShape)
                            .background(DocColors.Elevated)
                            .clickable(
                                interactionSource = sheetInteraction,
                                indication = null,
                                enabled = editable && !previewing,
                                onClickLabel = "Edit document",
                            ) { focusRequester.requestFocus() }
                            .padding(sheetPadding),
                    ) {
                        when {
                            previewing -> MarkdownView(field.text)
                            editable -> BasicTextField(
                                value = field,
                                onValueChange = { onFieldChange(it) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics { contentDescription = "Document text in ${target.name}" }
                                    .focusRequester(focusRequester)
                                    .onFocusChanged { editorFocused = it.isFocused }
                                    .bringIntoViewRequester(caretRequester),
                                textStyle = textStyle(capability),
                                cursorBrush = SolidColor(DocColors.Accent),
                                keyboardOptions = keyboardOptions(capability),
                                visualTransformation = if (isJson && jsonSpans.isNotEmpty()) {
                                    JsonHighlightTransformation(
                                        spans = jsonSpans,
                                        colors = jsonColors(),
                                        fallback = DocColors.Foreground,
                                    )
                                } else {
                                    VisualTransformation.None
                                },
                                onTextLayout = { textLayout = it },
                                decorationBox = { inner ->
                                    Box {
                                        if (field.text.isEmpty()) {
                                            Text(
                                                if (isJson) "{\n  \n}" else "Start writing…",
                                                style = textStyle(capability).copy(color = DocColors.Faint),
                                            )
                                        }
                                        inner()
                                    }
                                },
                            )

                            else -> SelectionContainer {
                                Text(field.text.ifEmpty { "This document is empty." }, style = textStyle(capability))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            TransientNoticeOverlay(
                controller = controller,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp),
            )
        }

        DividerLine()
        // The action earns presence only where the automatic model will not
        // act: conflicts and attention states — or paused sync, where the
        // user took manual control and a manual send is the design rather
        // than a leftover. Everything else is already handled: autosend
        // pushes idle edits within seconds when connected, offline edits
        // queue the moment they are written. A button that is always there
        // means nothing; appearing only when needed, its presence is the
        // signal.
        val footerAction = if (editable && !imeVisible) {
            when {
                busy -> "Sending…"
                state == DocState.CONFLICT -> "Review conflict"
                state == DocState.UNKNOWN_OUTCOME ||
                    state == DocState.ATTENTION_REQUIRED ||
                    state == DocState.RECOVERY_REQUIRED -> "Try sending again"
                state == DocState.PAUSED && dirty -> "Send to Windows"
                else -> null
            }
        } else {
            null
        }
        SaveStatusFooter(
            visual = saveVisual,
            dirty = dirty,
            savedAt = savedAt,
            words = counts?.first,
            characters = counts?.second,
            // Line and column are a programmer's instrument — meaningful in
            // structured text, noise beside prose. The footer sees them only
            // where they help.
            line = if (isJson) cursorPosition?.first else null,
            column = if (isJson) cursorPosition?.second else null,
            compact = imeVisible,
            actionLabel = footerAction,
            actionEnabled = !busy && (
                state == DocState.CONFLICT ||
                    state == DocState.UNKNOWN_OUTCOME ||
                    state == DocState.ATTENTION_REQUIRED ||
                    state == DocState.RECOVERY_REQUIRED ||
                    (state == DocState.PAUSED && dirty)
                ),
            onAction = {
                if (state == DocState.CONFLICT) {
                    if (field.text != baseline) {
                        controller.persistDraftInBackground(target.fileId, baseRev, field.text)
                    }
                    controller.selectTab(Tab.CONFLICTS)
                } else {
                    send()
                }
            },
        )
    }

    if (showVersions) {
        ModalBottomSheet(
            onDismissRequest = { showVersions = false },
            containerColor = DocColors.Elevated,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Text(target.name, style = MaterialTheme.typography.titleLarge, color = DocColors.Foreground)
                Text(
                    "Verified versions saved by Windows. Restoring creates a new revision; it does not erase history.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Muted,
                )
                VersionHistorySection(
                    historyKey = target.fileId,
                    versions = versions,
                    snapshotMaxBytes = snapshotMaxBytes,
                    currentSize = documentSize,
                    loadError = versionsError,
                    preview = versionPreview,
                    previewFor = versionPreviewFor,
                    message = versionMessage,
                    busy = versionBusy,
                    canWrite = permissionEditable,
                    canPreview = Capabilities.isText(capability),
                    monospacePreview = capability in setOf("json", "xml"),
                    onPreview = { toggleVersionPreview(it) },
                    onRestore = { beginVersionRestore(it) },
                )
                Spacer(Modifier.height(18.dp))
            }
        }
    }

    val restoringVersion = restoreVersionTarget
    if (restoringVersion != null) {
        ConfirmDialog(
            title = "Restore revision ${restoringVersion.rev}?",
            body = buildString {
                append(target.name)
                append(" will return to the selected version on the PC. The PC first keeps the version it replaces in history, so this restore can be undone.")
                if (field.text != baseline || DocumentStateResolver.mayNeedHostAction(state)) {
                    append("\n\nThe text currently open on this phone is not deleted. If it no longer matches the restored PC revision, it will need a conflict decision.")
                }
            },
            confirmLabel = "Restore",
            onConfirm = { restoreVersion(restoringVersion) },
            onDismiss = { restoreVersionTarget = null },
        )
    }

    if (confirmRevert) {
        ConfirmDialog(
            title = "Discard this draft?",
            body = "Your unsent edits to ${target.name} will be removed from this phone. The copy on Windows is not changed.",
            confirmLabel = "Discard draft",
            destructive = true,
            onConfirm = { revertDraft() },
            onDismiss = { confirmRevert = false },
        )
    }
}

private fun saveVisual(
    editable: Boolean,
    saving: Boolean,
    dirty: Boolean,
    state: DocState,
    connection: Connection,
): SaveVisual {
    if (!editable) return SaveVisual("Read only", Tone.MUTED)
    if (saving) return SaveVisual("Saving here…", Tone.INFO)
    if (dirty) return SaveVisual("Unsaved changes", Tone.WARNING)
    // Reachability is part of the document's state. “No unsaved edits” alone
    // would make an unreachable PC look the same as a live one.
    when (connection) {
        Connection.OFFLINE -> return SaveVisual("Windows unreachable", Tone.WARNING)
        Connection.ACCESS_REFUSED -> return SaveVisual("Access refused", Tone.DANGER)
        Connection.CERTIFICATE_REFUSED -> return SaveVisual("Certificate refused", Tone.DANGER)
        Connection.CHECKING -> return SaveVisual("Checking Windows…", Tone.MUTED)
        Connection.ONLINE -> Unit
    }
    return when (state) {
        DocState.CONFLICT -> SaveVisual("Needs decision", Tone.DANGER)
        DocState.ATTENTION_REQUIRED, DocState.RECOVERY_REQUIRED, DocState.ERROR ->
            SaveVisual("Needs attention", Tone.DANGER)

        DocState.SYNCING -> SaveVisual("Sending…", Tone.INFO)
        DocState.WAITING_TO_SYNC, DocState.PAUSED -> SaveVisual("Waiting for Windows", Tone.WARNING)
        DocState.UNKNOWN_OUTCOME -> SaveVisual("Confirming…", Tone.WARNING)
        DocState.HOST_COMMITTED_PENDING_RECONCILE -> SaveVisual("Windows saved it · confirming", Tone.INFO)
        DocState.RECONCILED_WITH_HOST -> if (connection != Connection.ONLINE) {
            SaveVisual("Confirmed on Windows", Tone.MUTED)
        } else {
            SaveVisual("Saved to Windows", Tone.SUCCESS)
        }
        DocState.SAVED_LOCALLY -> SaveVisual("Saved on this phone", Tone.WARNING)
        DocState.OFFLINE_PREPARED -> SaveVisual("Ready offline", Tone.MUTED)
        DocState.REMOTE, DocState.CACHED -> SaveVisual("No unsaved edits", Tone.MUTED)
        else -> SaveVisual("No unsaved edits", Tone.MUTED)
    }
}

@Composable
private fun EditorSaveBadge(visual: SaveVisual) {
    val palette = DocColors.palette()
    val fg = when (visual.tone) {
        Tone.SUCCESS -> palette.success
        Tone.WARNING -> palette.warning
        Tone.DANGER -> palette.danger
        Tone.INFO -> palette.info
        Tone.MUTED -> palette.muted
    }
    val bg = when (visual.tone) {
        Tone.SUCCESS -> palette.successSoft
        Tone.WARNING -> palette.warningSoft
        Tone.DANGER -> palette.dangerSoft
        Tone.INFO -> palette.infoSoft
        Tone.MUTED -> palette.subtle
    }
    Row(
        Modifier
            .widthIn(max = if (LocalConfiguration.current.fontScale >= 1.3f) 320.dp else 160.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(5.dp).clip(RoundedCornerShape(999.dp)).background(fg))
        Text(
            visual.label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}


@Composable
private fun EditorToolDivider() {
    Box(
        Modifier
            .width(1.dp)
            .height(24.dp)
            .background(DocColors.Border),
    )
}

@Composable
private fun EditorToolChip(text: String, onClick: () -> Unit) {
    // Formatting tools are occasional companions, not the document. The
    // bordered app-wide Chip dresses them as primary actions and the audit
    // measured the cost: a loud persistent row pushing the writing surface
    // down. These are whispers — present, reachable, and quiet.
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = DocColors.Muted,
        modifier = Modifier
            .clip(RoundedCornerShape(DocRadii.pill))
            .pressable(label = text, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun SaveStatusFooter(
    visual: SaveVisual,
    dirty: Boolean,
    savedAt: Long?,
    words: Int?,
    characters: Int?,
    line: Int?,
    column: Int?,
    compact: Boolean,
    actionLabel: String?,
    actionEnabled: Boolean,
    onAction: () -> Unit,
) {
    val palette = DocColors.palette()
    val fg = when (visual.tone) {
        Tone.SUCCESS -> palette.success
        Tone.WARNING -> palette.warning
        Tone.DANGER -> palette.danger
        Tone.INFO -> palette.info
        Tone.MUTED -> palette.faint
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 32.dp else TouchTarget)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val statusText = when {
            dirty -> "Unsaved changes — saving here automatically"
            savedAt != null -> "${visual.label} · ${clock(savedAt)}"
            // The header already carries a calm success/neutral state. Repeating
            // it in the footer adds noise without helping the next action.
            visual.tone == Tone.SUCCESS || visual.tone == Tone.MUTED -> ""
            else -> visual.label
        }
        if (statusText.isNotEmpty()) {
            Text(
                statusText,
                style = MaterialTheme.typography.labelSmall,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (actionLabel != null) {
            Spacer(Modifier.width(8.dp))
            EditorFooterAction(
                label = actionLabel,
                enabled = actionEnabled,
                onClick = onAction,
            )
        } else if (!compact && words != null && characters != null) {
            Text(
                "$words ${EditorTools.noun(words, "word", "words")} · " +
                    "${String.format(Locale.getDefault(), "%,d", characters)} " +
                    EditorTools.noun(characters, "char", "chars"),
                style = MaterialTheme.typography.labelSmall,
                color = DocColors.Faint,
            )
            if (line != null && column != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "Ln $line, Col $column",
                    style = MaterialTheme.typography.labelSmall,
                    color = DocColors.Faint,
                )
            }
        }
    }
}


@Composable
private fun EditorFooterAction(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .clip(RoundedCornerShape(DocRadii.pill))
            .semantics { contentDescription = label }
            .pressable(enabled = enabled, label = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(DocRadii.pill))
                .background(if (enabled) DocColors.Ink else DocColors.Subtle)
                .padding(horizontal = 13.dp, vertical = 6.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = if (enabled) DocColors.OnInk else DocColors.Faint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun JsonStatusLine(issue: JsonIssue?, checked: Boolean, empty: Boolean) {
    val palette = DocColors.palette()
    val color = when {
        empty -> DocColors.Faint
        !checked -> DocColors.Faint
        issue == null -> palette.success
        else -> palette.warning
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            when {
                empty -> "JSON · empty document"
                !checked -> "Checking JSON…"
                issue == null -> "Valid JSON"
                else -> "JSON · ${issue.label}"
            },
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FindReplacePanel(
    query: String,
    onQuery: (String) -> Unit,
    replacement: String,
    onReplacement: (String) -> Unit,
    matchCase: Boolean,
    onMatchCase: (Boolean) -> Unit,
    count: Int,
    index: Int,
    note: String?,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onReplace: () -> Unit,
    onReplaceAll: () -> Unit,
    canReplace: Boolean,
    onClose: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(DocColors.Subtle)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EditorSearchField(
                value = query,
                onValueChange = onQuery,
                placeholder = "Find in document",
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                when {
                    query.isEmpty() -> ""
                    count == 0 -> "No matches"
                    else -> "${index + 1}/$count"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (query.isNotEmpty() && count == 0) DocColors.Danger else DocColors.Faint,
                maxLines = 1,
            )
            Text(
                "Aa",
                style = MaterialTheme.typography.labelLarge,
                color = if (matchCase) DocColors.Accent else DocColors.Faint,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .semantics {
                        contentDescription = if (matchCase) "Match case, on" else "Match case, off"
                    }
                    .pressable(label = "Match case", onClick = { onMatchCase(!matchCase) })
                    .padding(horizontal = 7.dp, vertical = 8.dp),
            )
            IconAction(DocIconKind.Back, "Previous match", enabled = count > 0, onClick = onPrevious)
            IconAction(DocIconKind.Chevron, "Next match", enabled = count > 0, onClick = onNext)
            IconAction(DocIconKind.Close, "Close find", onClick = onClose)
        }
        if (canReplace) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                EditorSearchField(
                    value = replacement,
                    onValueChange = onReplacement,
                    placeholder = "Replace with",
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    note ?: "Replace",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (note != null) DocColors.Success else DocColors.Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .pressable(label = "Replace current match", enabled = query.isNotEmpty(), onClick = onReplace)
                        .padding(horizontal = 7.dp, vertical = 8.dp),
                )
                Text(
                    "All",
                    style = MaterialTheme.typography.labelLarge,
                    color = DocColors.Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .pressable(label = "Replace all matches", enabled = query.isNotEmpty(), onClick = onReplaceAll)
                        .padding(horizontal = 7.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun EditorSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(DocColors.Elevated)
            .padding(horizontal = 9.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    style = MaterialTheme.typography.bodySmall,
                    color = DocColors.Faint,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = placeholder },
                textStyle = MaterialTheme.typography.bodySmall.copy(color = DocColors.Foreground),
                cursorBrush = SolidColor(DocColors.Accent),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrect = false,
                    keyboardType = KeyboardType.Text,
                ),
            )
        }
    }
}

@Composable
private fun MarkdownTools(
    onHeading: () -> Unit,
    onList: () -> Unit,
    onLink: () -> Unit,
    onCode: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EditorToolChip("H1", onClick = onHeading)
        EditorToolChip("List", onClick = onList)
        EditorToolChip("Link", onClick = onLink)
        EditorToolChip("Code block", onClick = onCode)
    }
}

@Composable
private fun SelectionTools(
    onBold: () -> Unit,
    onItalic: () -> Unit,
    onCode: () -> Unit,
    onLink: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .background(DocColors.AccentSoft)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Selection",
            style = MaterialTheme.typography.labelSmall,
            color = DocColors.Muted,
        )
        Chip("Bold", false, onClick = onBold)
        Chip("Italic", false, onClick = onItalic)
        Chip("Code", false, onClick = onCode)
        Chip("Link", false, onClick = onLink)
    }
}

@Composable
private fun textStyle(capability: String): TextStyle = when (capability) {
    "json", "xml" -> TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
        color = DocColors.Foreground,
    )

    "markdown" -> TextStyle(
        fontFamily = DocSerif,
        fontSize = 17.sp,
        lineHeight = 26.sp,
        color = DocColors.Foreground,
    )

    else -> TextStyle(
        fontFamily = DocSans,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        color = DocColors.Foreground,
    )
}

private fun keyboardOptions(capability: String): KeyboardOptions = KeyboardOptions(
    capitalization = if (capability == "json" || capability == "xml") {
        KeyboardCapitalization.None
    } else {
        KeyboardCapitalization.Sentences
    },
    autoCorrect = capability != "json" && capability != "xml",
    keyboardType = KeyboardType.Text,
)

@Composable
private fun jsonColors(): Map<JsonTokenKind, Color> = mapOf(
    JsonTokenKind.Key to DocColors.Accent,
    JsonTokenKind.String to DocColors.Success,
    JsonTokenKind.Number to DocColors.Warning,
    JsonTokenKind.Keyword to DocColors.Accent,
    JsonTokenKind.Punctuation to DocColors.Muted,
    JsonTokenKind.Invalid to DocColors.Danger,
)

private class JsonHighlightTransformation(
    private val spans: List<JsonSpan>,
    private val colors: Map<JsonTokenKind, Color>,
    private val fallback: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val builder = AnnotatedString.Builder(text)
        spans.forEach { span ->
            val start = span.start.coerceIn(0, text.length)
            val end = span.end.coerceIn(start, text.length)
            if (start < end) {
                builder.addStyle(SpanStyle(color = colors[span.kind] ?: fallback), start, end)
            }
        }
        return TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
    }
}

private fun clock(at: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
