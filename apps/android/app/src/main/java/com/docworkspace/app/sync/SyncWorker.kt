package com.docworkspace.app.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.docworkspace.app.data.AppDatabase
import com.docworkspace.app.data.FileStore
import com.docworkspace.app.data.SecureStore
import com.docworkspace.app.net.HostApi
import java.util.concurrent.TimeUnit

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        // A user-visible pause must also stop background work, otherwise the
        // state would be a label rather than a behaviour.
        val prefs = applicationContext.getSharedPreferences("docworkspace", Context.MODE_PRIVATE)
        if (prefs.getBoolean("sync_paused", false)) return Result.success()

        val db = AppDatabase.get(applicationContext)
        val secrets = SecureStore(applicationContext)
        val files = FileStore(applicationContext)
        val host = db.hostDao().first() ?: return Result.success()
        val token = secrets.token(host.id) ?: return Result.success()
        val routes = com.docworkspace.app.core.HostAddress.routes(host.baseUrl, host.routes)
        val engine = SyncEngine(db, files) { HostApi(routes.firstOrNull() ?: host.baseUrl, host.fingerprint, token) }
        // Push local edits first, then pull PC-side changes into every cached copy.
        val report = engine.syncAll()
        // Only an unreachable PC is worth an automatic retry. A rejected op
        // will not change by itself, and an UNKNOWN outcome needs the host's
        // recovery or a person's decision; retrying either in the background
        // would hide the reason and keep waking the radio for nothing.
        return if (report.waiting > 0) Result.retry() else Result.success()
    }

    companion object {
        private const val ONE_SHOT = "docworkspace-sync-now"
        private const val PERIODIC = "docworkspace-sync-periodic"

        fun requestNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(networkConstraint())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            // KEEP: a user tap must not cancel a push that is already in flight,
            // which would turn a clean result into an ambiguous one.
            WorkManager.getInstance(context).enqueueUniqueWork(ONE_SHOT, ExistingWorkPolicy.KEEP, request)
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
         * The host is on the local network, so cellular data cannot reach it.
         * UNMETERED (Wi-Fi/Ethernet) avoids waking the radio every 15 minutes
         * to fail. This is a constraint, not a promise: WorkManager may defer
         * or skip a run under Doze, battery saver or an OEM restriction.
         */
        private fun networkConstraint() = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .build()
    }
}
