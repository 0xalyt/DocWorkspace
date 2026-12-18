package com.docworkspace.app.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.Diagnostics
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.HostRouteStore
import com.docworkspace.app.core.HostAddress
import com.docworkspace.app.core.RemotePhoneAccess
import com.docworkspace.app.data.SecureStore
import com.docworkspace.app.net.HostApi
import java.util.concurrent.TimeUnit

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // A user-visible pause must also stop background work, otherwise the
        // state would be a label rather than a behaviour.
        val prefs = applicationContext.getSharedPreferences("docworkspace", Context.MODE_PRIVATE)
        if (prefs.getBoolean("sync_paused", false)) return Result.success()

        val diagnostics = Diagnostics.get(applicationContext)
        val db = AppDatabase.get(applicationContext)
        val secrets = SecureStore(applicationContext)
        val files = FileStore(applicationContext)
        val host = db.hostDao().first() ?: return Result.success()
        val token = secrets.token(host.id) ?: return Result.success()
        val routes = HostAddress.prioritizeRoutes(
            HostAddress.routes(host.baseUrl, host.routes),
            HostAddress.decodeRouteMeta(host.routeMeta),
            vpnActive = runCatching { RemotePhoneAccess.isVpnActive(applicationContext) }.getOrDefault(false),
        )
        // Bulk passes still use one client for the whole pass, but that client
        // must be chosen by probing the saved routes first. Using only the old
        // primary made background sync dark after the PC moved networks even
        // though foreground browsing had a working fallback.
        val selected = try {
            HostAddress.firstRouteConcurrent(routes) { route ->
                HostApi(route, host.fingerprint, token, connectTimeoutMs = 2_500).health()
            }
        } catch (error: Throwable) {
            // No answer is transient; a certificate refusal is not. The latter
            // must stop quietly until the person pairs again, not wake the radio
            // every few minutes forever.
            val routeMiss = HostAddress.isRouteMiss(error)
            diagnostics.record(
                "sync",
                if (routeMiss) "background sync found no answering PC route" else "background sync stopped after certificate or access refusal",
                level = if (routeMiss) "info" else "error",
            )
            return if (routeMiss) Result.retry() else Result.success()
        }
        val (route, health) = selected
        HostRouteStore.persistObservedRoutes(db, route, health)
        val mirrorOnly = inputData.getBoolean(KEY_MIRROR_ONLY, false)
        val engine = SyncEngine(db, files) { HostApi(route, host.fingerprint, token) }
        // Push local edits first, then pull PC-side changes into every cached copy.
        // A mirror watchdog has already been woken for a durable download; it
        // must not make that download wait behind unrelated journal work.
        val report = if (mirrorOnly) {
            SyncEngine.Report(0, 0, 0, 0, null)
        } else try {
            engine.syncAll()
        } catch (error: Throwable) {
            diagnostics.record(
                "sync",
                "background sync stopped with an unexpected error: ${error.message ?: error.javaClass.simpleName}",
                level = "error",
            )
            return Result.failure()
        }
        val mirrorArrived = try {
            MirrorEngine(db, files, { HostApi(route, host.fingerprint, token) }, { secrets.storageQuotaBytes }).keepUp()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            0
        }
        diagnostics.record(
            "sync",
            "background sync finished: applied=${report.applied} pulled=${report.pulled + mirrorArrived} conflicts=${report.conflicts} failed=${report.failed} unknown=${report.unknown} waiting=${report.waiting}",
            level = if (report.failed > 0 || report.unknown > 0) "error" else "info",
        )
        val mirrorWaiting = db.mirrorDao().due().any {
            it.state == MirrorEngine.STATE_QUEUED || it.state == MirrorEngine.STATE_RUNNING
        }
        // Only an unreachable PC is worth an automatic retry. A rejected op
        // will not change by itself, and an UNKNOWN outcome needs the host's
        // recovery or a person's decision; retrying either in the background
        // would hide the reason and keep waking the radio for nothing.
        return if (report.waiting > 0 || mirrorWaiting) Result.retry() else Result.success()
    }

    companion object {
        private const val ONE_SHOT = "docworkspace-sync-now"
        private const val MIRROR_ONE_SHOT = "docworkspace-mirror-now"
        private const val PERIODIC = "docworkspace-sync-periodic"
        private const val KEY_MIRROR_ONLY = "mirror_only"

        fun requestNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(networkConstraint())
                // Network transitions are exactly the moment a remote route can
                // become useful. Ask Android to run immediately when quota allows;
                // the fallback remains ordinary deferrable work, never a fake
                // realtime guarantee.
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            // KEEP: a user tap must not cancel a push that is already in flight,
            // which would turn a clean result into an ambiguous one.
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, request)
        }

        /** Watchdog for durable mirror intent; it does not duplicate ordinary edit sync. */
        fun requestMirrorNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInputData(workDataOf(KEY_MIRROR_ONLY to true))
                .setConstraints(networkConstraint())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            // Append rather than replace: a second scope queued while one watchdog is active
            // still gets its own process-death safety net without cancelling the transfer.
            WorkManager.getInstance(context).enqueueUniqueWork(MIRROR_ONE_SHOT, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(networkConstraint())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
                .build()
            // UPDATE applies changed constraints and backoff to an existing
            // schedule; KEEP would leave an old CONNECTED policy in place after
            // this version moves to unmetered-only work.
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        /**
         * Any network may carry the route now: Wi-Fi for LAN, mobile data for
         * a private overlay or a user-managed forward. WorkManager still decides
         * when the radio wakes; this constraint only stops the platform from
         * incorrectly declaring cellular routes unreachable.
         */
        private fun networkConstraint() = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
    }
}
