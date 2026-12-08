package com.docworkspace.app.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.docworkspace.app.core.OnboardingFlow
import com.docworkspace.app.core.OnboardingStep
import com.docworkspace.app.core.Tone
import com.docworkspace.app.data.HostEntity
import com.docworkspace.app.data.Repository
import com.docworkspace.app.sync.SyncEngine
import com.docworkspace.app.sync.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

enum class Tab(val label: String, val icon: DocIconKind, val visible: Boolean = true) {
    HOME("Home", DocIconKind.Home),
    BROWSE("Files", DocIconKind.Folder),
    OFFLINE("Offline", DocIconKind.Cloud),
    CONFLICTS("Resolve", DocIconKind.Alert),
    SETTINGS("Settings", DocIconKind.Settings),
    /** Reached from Settings, not a peer destination in the bars. */
    STORAGE("Storage", DocIconKind.Storage, visible = false),
}

/** What the phone currently knows about the PC. */
enum class Connection {
    CHECKING,
    ONLINE,
    OFFLINE,
}

data class EditTarget(
    val fileId: String,
    val name: String,
    val rootId: String,
    val relPath: String,
    val editable: Boolean,
    /** text, markdown, json or xml; drives typography and affordances. */
    val capability: String = "text",
)

data class Notice(val title: String, val body: String, val tone: Tone)

/**
 * Application-level state: who the host is, which tab is open, which document
 * is being edited and the shared sync status. Screen-local state (the current
 * folder, the text being typed) stays in the screen that owns it.
 */
class AppController(
    val repo: Repository,
    private val scope: CoroutineScope,
    private val context: Context,
) {
    private val prefs = context.getSharedPreferences("docworkspace", Context.MODE_PRIVATE)

    var host by mutableStateOf<HostEntity?>(null)
        private set
    var connection by mutableStateOf(Connection.CHECKING)
        private set
    val connected: Boolean get() = connection == Connection.ONLINE
    var introDone by mutableStateOf(prefs.getBoolean("intro_done", false))
        private set
    /** User choice, persisted; automatic sync is genuinely off, not just hidden. */
    var syncPaused by mutableStateOf(prefs.getBoolean("sync_paused", false))
        private set
    var tab by mutableStateOf(Tab.HOME)
        private set
    var editing by mutableStateOf<EditTarget?>(null)
        private set

    /** Last folder visited in Browse; survives rotation, resizes and tab changes. */
    var browseRootId by mutableStateOf<String?>(null)
        private set
    var browsePath by mutableStateOf("")
        private set
    var pendingCount by mutableStateOf(0)
        private set
    var conflictCount by mutableStateOf(0)
        private set
    var syncing by mutableStateOf(false)
        private set
    var lastSyncedAt by mutableStateOf<Long?>(null)
        private set
    /** Every edit still owed to the PC, with its real stage. */
    var syncIssues by mutableStateOf<List<SyncEngine.SyncIssue>>(emptyList())
        private set
    var lastSyncSummary by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<Notice?>(null)

    fun start() {
        scope.launch {
            // Rebuild drafts whose journal file survived a crash that killed the
            // process before the Room row was written.
            withContext(Dispatchers.IO) { repo.recoverOrphanDrafts() }
            refreshHost()
        }
        SyncWorker.schedulePeriodic(context)
    }

    fun setSyncPause(paused: Boolean) {
        syncPaused = paused
        prefs.edit().putBoolean("sync_paused", paused).apply()
        if (paused) {
            notice = Notice(
                "Sync paused",
                "Your edits stay saved on this phone. Resume whenever you want them sent to the PC.",
                Tone.INFO,
            )
        } else {
            syncNow(announce = false, force = true)
        }
    }

    fun onboardingStep(): OnboardingStep =
        OnboardingFlow.resume(
            stored = prefs.getString(OnboardingFlow.STEP_KEY, null),
            hasHost = host != null,
            introDone = introDone,
        )

    fun rememberOnboardingStep(step: OnboardingStep) {
        prefs.edit().putString(OnboardingFlow.STEP_KEY, OnboardingFlow.storedValue(step)).apply()
    }

    /** Called only after the PC issued a token and the workspace is usable. */
    fun completeIntro() {
        introDone = true
        prefs.edit()
            .putBoolean("intro_done", true)
            .putString(OnboardingFlow.STEP_KEY, OnboardingFlow.storedValue(OnboardingStep.DONE))
            .apply()
        tab = Tab.HOME
        refreshHost()
    }

    fun refreshHost() {
        scope.launch {
            host = repo.host()
            refreshCounts()
            if (host != null) checkConnection()
        }
    }

    /**
     * Changes only the route to the paired PC. The identity and the pinned
     * certificate are untouched, so this cannot silently trust a different PC.
     */
    fun changeHostAddress(raw: String) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { repo.updateHostAddress(raw) }
            result.onSuccess { url ->
                host = repo.host()
                connection = Connection.CHECKING
                notice = Notice(
                    "Address saved",
                    "This phone now looks for ${host?.name ?: "your PC"} at $url. " +
                        "The pairing and the pinned certificate did not change.",
                    Tone.INFO,
                )
                checkConnection()
            }.onFailure { error ->
                notice = Notice(
                    "That address will not work",
                    error.message ?: "Use https://address:port",
                    Tone.WARNING,
                )
            }
        }
    }

    private suspend fun refreshCounts() {
        val (pending, conflicts) = withContext(Dispatchers.IO) { repo.counts() }
        pendingCount = pending
        conflictCount = conflicts
    }

    /** Asks the PC whether it is reachable right now. Never throws. */
    fun checkConnection() {
        if (host == null) {
            connection = Connection.OFFLINE
            return
        }
        if (connection != Connection.ONLINE) connection = Connection.CHECKING
        scope.launch {
            val reachable = withContext(Dispatchers.IO) {
                try {
                    repo.api()?.health() != null
                } catch (_: IOException) {
                    false
                } catch (_: Exception) {
                    false
                }
            }
            connection = if (reachable) Connection.ONLINE else Connection.OFFLINE
        }
    }

    fun selectTab(next: Tab) {
        editing = null
        tab = next
        scope.launch { refreshCounts() }
    }

    fun rememberBrowseLocation(rootId: String?, path: String) {
        browseRootId = rootId
        browsePath = path
    }

    fun openEditor(target: EditTarget) {
        editing = target
    }

    /**
     * The caret is part of the editing session, not just the buffer. It lives in
     * a small preference so a force-stop during a typing pause can still reopen
     * at the same place; the text itself lives in the durable journal.
     */
    fun editorSelection(fileId: String): Pair<Int, Int>? {
        val raw = prefs.getString("editor_cursor_$fileId", null) ?: return null
        val parts = raw.split(':')
        if (parts.size != 2) return null
        val start = parts[0].toIntOrNull() ?: return null
        val end = parts[1].toIntOrNull() ?: return null
        return start.coerceAtLeast(0) to end.coerceAtLeast(0)
    }

    fun rememberEditorSelection(fileId: String, start: Int, end: Int) {
        prefs.edit().putString("editor_cursor_$fileId", "$start:$end").apply()
    }

    fun closeEditor() {
        editing = null
        scope.launch { refreshCounts() }
    }

    /**
     * Journal write that outlives the editor's composition, used when the app
     * goes to the background or the editor closes mid-sentence.
     */
    fun persistDraftInBackground(fileId: String, baseRev: Long, content: String) {
        scope.launch { withContext(Dispatchers.IO) { repo.saveDraft(fileId, baseRev, content) } }
    }

    /**
     * Push edits, then pull PC-side changes. [announce] is false for the quiet
     * sync triggered when a screen opens, so the user is not interrupted.
     */
    fun syncNow(announce: Boolean = true, force: Boolean = false) {
        if (syncing || host == null) return
        if (syncPaused && !force) {
            if (announce) {
                notice = Notice(
                    "Sync is paused",
                    "Turn automatic sync back on in Settings to send your edits.",
                    Tone.INFO,
                )
            }
            return
        }
        syncing = true
        scope.launch {
            val report = withContext(Dispatchers.IO) { repo.syncNow(force) }
            syncing = false
            lastSyncedAt = System.currentTimeMillis()
            refreshCounts()
            syncIssues = withContext(Dispatchers.IO) { repo.engine.issues() }
            when {
                // Only an unreachable PC is a connection fact. A rejected op or
                // an unconfirmed result says nothing about reachability, so it
                // must not switch the UI to "offline".
                report.waiting > 0 -> connection = Connection.OFFLINE
                report.unknown > 0 || report.failed > 0 -> Unit
                else -> connection = Connection.ONLINE
            }
            lastSyncSummary = report.message
            if (announce) {
                notice = Notice(
                    title = when {
                        report.conflicts > 0 -> "A document needs your decision"
                        report.failed > 0 -> "Sync needs attention"
                        report.unknown > 0 -> "Could not confirm with your PC yet"
                        report.waiting > 0 -> "Waiting for your PC"
                        report.pulled > 0 -> "Updated from your PC"
                        report.applied > 0 -> "Saved to your PC"
                        else -> "Up to date"
                    },
                    body = report.message
                        ?: "Everything on this phone matches the PC.",
                    tone = when {
                        report.failed > 0 -> Tone.DANGER
                        report.conflicts > 0 || report.unknown > 0 || report.waiting > 0 -> Tone.WARNING
                        report.pulled > 0 -> Tone.INFO
                        else -> Tone.SUCCESS
                    },
                )
                // The confirmation the eyes may miss on a busy screen. Only for
                // a sync the person actually asked for, and only when something
                // changed: a background tick must never buzz.
                when {
                    report.failed > 0 || report.conflicts > 0 -> DocHaptics.warning()
                    report.applied > 0 || report.pulled > 0 -> DocHaptics.success()
                    else -> Unit
                }
            }
        }
    }

    fun refreshSyncIssues() {
        scope.launch {
            syncIssues = withContext(Dispatchers.IO) { repo.engine.issues() }
        }
    }

    /**
     * Retry now — safe because every op keeps its original id. Work that gave up
     * after the bounded attempts is requeued first, except rows owned by an open
     * conflict, which need an explicit decision.
     */
    fun retrySync() {
        scope.launch {
            withContext(Dispatchers.IO) { repo.retryFailed() }
            syncNow(announce = true, force = true)
        }
    }

    fun afterConflictChange() {
        scope.launch { refreshCounts() }
    }

    fun dismissNotice() {
        notice = null
    }

    fun setNotice(title: String, body: String, tone: Tone = Tone.INFO) {
        notice = Notice(title, body, tone)
    }
}
