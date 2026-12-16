package com.docworkspace.app.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.docworkspace.app.BuildConfig
import com.docworkspace.app.core.DiagnosticsLog
import com.docworkspace.app.core.HostAddress
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android-side local diagnostics. Recording must never make sync or editing
 * fail, so every write is best-effort; export is the only deliberate user act.
 */
class Diagnostics(
    private val context: Context,
    private val database: () -> AppDatabase = { AppDatabase.get(context.applicationContext) },
) {
    private val logDir: File = File(context.filesDir, "diagnostics")

    fun record(category: String, message: String, level: String = "info") {
        runCatching { DiagnosticsLog.append(logDir, category, message, level = level) }
    }

    private fun timestamp(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(ms))

    private suspend fun workspaceReport(): String {
        val db = database()
        val cache = db.cacheDao().all()
        val draftCount = db.draftDao().count()
        val outboxCounts = db.outboxDao().stateCounts()
        val mirrorCounts = db.mirrorDao().stateCounts()
        val openConflicts = db.conflictDao().openCount()
        val shares = db.shareDao().all()
        val backingPresent = cache.count { File(it.localPath).isFile }
        val outboxStates = outboxCounts.joinToString(", ") { "${it.state}=${it.count}" }.ifBlank { "none" }
        val mirrorStates = mirrorCounts.joinToString(", ") { "${it.state}=${it.count}" }.ifBlank { "none" }
        return buildString {
            append("Cached documents: ${cache.size} total, $backingPresent backing files present, ")
            append("${cache.count { it.pinned }} protected offline, ${cache.count { it.hostDeleted }} removed on PC\n")
            append("Local drafts: $draftCount\n")
            append("Pending operations: $outboxStates\n")
            append("Open conflicts: $openConflicts\n")
            append("Offline share jobs: $mirrorStates\n")
            append("Remembered shares: ${shares.size} (${shares.count { it.accessMode == "EDIT" }} editable, ")
            append("${shares.count { it.paused }} paused, ${shares.count { it.missing }} unavailable)\n")
        }
    }

    private suspend fun hostReport(connectionLabel: String, activeRoute: String?): String {
        val host = database().hostDao().first() ?: return "Paired PC: none\n"
        val routes = HostAddress.routes(host.baseUrl, host.routes)
        val routeMeta = HostAddress.decodeRouteMeta(host.routeMeta)
        val manualRoutes = HostAddress.routeList(host.manualRoutes)
        val routeLines = routes.joinToString("\n") { route ->
            val kind = HostAddress.routeKindLabel(HostAddress.routeKind(route, routeMeta[route]))
            val provenance = if (manualRoutes.contains(route)) "manually saved" else "PC-reported"
            "- $route ($kind, $provenance)"
        }.ifBlank { "none" }
        return buildString {
            append("Paired PC: yes\n")
            append("PC name: ${host.name}\n")
            append("PC id: ${host.id}\n")
            append("Pinned certificate fingerprint: ${host.fingerprint}\n")
            append("Connection now: $connectionLabel\n")
            append("Route answering now: ${activeRoute ?: "none"}\n")
            append("Saved routes:\n$routeLines\n")
            append("Hidden route count: ${HostAddress.routeList(host.hiddenRoutes).size}\n")
        }
    }

    private suspend fun renderReport(connectionLabel: String, activeRoute: String?): String {
        val now = System.currentTimeMillis()
        val events = DiagnosticsLog.readRecent(logDir)
        return buildString {
            append("DocWorkspace Android diagnostics\n")
            append("Generated: ${timestamp(now)}\n")
            append("App version: ${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}\n")
            append("Android: ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}\n")
            append("Device: ${Build.MANUFACTURER} ${Build.MODEL}\n\n")
            append("Important privacy boundary\n")
            append("- This file was written only because you chose Export diagnostics. Nothing is sent automatically.\n")
            append("- It does not contain document contents, file or folder listings, device tokens, private keys or pairing codes.\n")
            append("- Text resembling user paths is redacted before export. Review the file before sending it; PC routes and device identity are included because connectivity cannot be diagnosed without them.\n\n")
            append("Connection\n")
            append(hostReport(connectionLabel, activeRoute))
            append("\nWorkspace\n")
            append(workspaceReport())
            append("\nRecent local diagnostic events (newest last, at most ${DiagnosticsLog.EXPORT_EVENT_LIMIT})\n")
            if (events.isEmpty()) {
                append("none recorded\n")
            } else {
                events.forEach { event ->
                    append("${timestamp(event.ts)} [${event.level}:${event.category}] ${DiagnosticsLog.redact(event.message)}\n")
                }
            }
        }
    }

    /** Writes the report atomically into cache so FileProvider can share exactly one explicit artifact. */
    suspend fun export(connectionLabel: String, activeRoute: String?): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            record("diagnostics", "diagnostic export requested")
            val report = renderReport(connectionLabel, activeRoute)
            val dir = File(context.cacheDir, "diagnostics-export")
            dir.mkdirs()
            dir.listFiles()?.forEach { it.delete() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
            val target = File(dir, "docworkspace-android-diagnostics-$stamp.txt")
            val temp = File(dir, "${target.name}.tmp")
            temp.writeText(report)
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            record("diagnostics", "diagnostic export completed")
            target
        }.onFailure { error ->
            record("diagnostics", "diagnostic export failed: ${error.message ?: error.javaClass.simpleName}", level = "error")
        }
    }

    companion object {
        @Volatile
        private var shared: Diagnostics? = null

        fun get(context: Context): Diagnostics = shared ?: synchronized(this) {
            shared ?: Diagnostics(context.applicationContext).also { shared = it }
        }

        fun shareIntent(context: Context, file: File): Intent {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "DocWorkspace Android diagnostics")
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("diagnostics", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return Intent.createChooser(send, "Share diagnostics").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}
