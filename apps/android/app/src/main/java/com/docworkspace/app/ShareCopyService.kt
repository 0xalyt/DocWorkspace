package com.docworkspace.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.docworkspace.app.core.ShareIntake
import com.docworkspace.app.data.Diagnostics
import com.docworkspace.app.data.Repository
import java.util.ArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Process-local completion events; durable rows remain the recovery mechanism after process death. */
object ShareCopyBus {
    data class Completion(
        val report: Repository.IncomingSharePrepareReport,
        val uris: List<Uri>,
    )

    private val _events = MutableSharedFlow<Completion>(extraBufferCapacity = 8)
    val events: SharedFlow<Completion> = _events

    suspend fun emit(completion: Completion) {
        _events.emit(completion)
    }
}

/**
 * Keeps the initial copy out of another app's temporary URI permission in a
 * foreground service. This does not make force-stop survivable; it makes the
 * much more ordinary backgrounding/system-reclaim path explicit and visible.
 */
class ShareCopyService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val activeCopies = AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uris = ShareIntake.streamList(intent)
        val allowHandled = intent?.getBooleanExtra(EXTRA_ALLOW_HANDLED, false) == true
        if (uris.isEmpty()) {
            stopIfIdle()
            return START_NOT_STICKY
        }
        createChannel()
        startForeground(COPY_NOTIFICATION_ID, notification("Copying shared files…", ongoing = true))
        activeCopies.incrementAndGet()
        scope.launch {
            var report: Repository.IncomingSharePrepareReport? = null
            try {
                report = withContext(Dispatchers.IO) {
                    Repository.get(applicationContext).prepareIncomingShares(uris, allowHandled)
                }
                Diagnostics.get(applicationContext).record(
                    "share",
                    "share copy finished; prepared=${report.prepared}; failures=${report.failed.size}; alreadyHandled=${report.alreadyHandled}",
                    level = if (report.failed.isEmpty()) "info" else "error",
                )
                ShareCopyBus.emit(ShareCopyBus.Completion(report, uris))
            } catch (error: Throwable) {
                Diagnostics.get(applicationContext).record(
                    "share",
                    "share copy stopped unexpectedly: ${error.message ?: error.javaClass.simpleName}",
                    level = "error",
                )
                val failure = Repository.IncomingSharePrepareReport(
                    batchId = "",
                    prepared = 0,
                    failed = listOf(
                        Repository.ImportFailure(
                            "Shared files",
                            error.message ?: "Android could not copy the shared files.",
                        ),
                    ),
                )
                ShareCopyBus.emit(ShareCopyBus.Completion(failure, uris))
            } finally {
                if (report != null) {
                    notifyOutcome(report)
                }
                if (activeCopies.decrementAndGet() <= 0) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopIfIdle()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun stopIfIdle() {
        if (activeCopies.get() <= 0) stopSelf()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Receiving shared files",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    private fun notification(text: String, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("DocWorkspace")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setSilent(true)
            .build()
    }

    private fun notifyOutcome(report: Repository.IncomingSharePrepareReport) {
        val text = when {
            report.prepared > 0 && report.failed.isEmpty() -> "Shared files are ready to place on your PC"
            report.prepared > 0 -> "Some shared files are ready; others need attention"
            report.alreadyHandled -> "That share was already handled"
            else -> "Shared files could not be received"
        }
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(RESULT_NOTIFICATION_ID, notification(text, ongoing = false))
        }
    }

    companion object {
        private const val CHANNEL_ID = "share-copy"
        private const val COPY_NOTIFICATION_ID = 4101
        private const val RESULT_NOTIFICATION_ID = 4102
        private const val EXTRA_ALLOW_HANDLED = "allowHandled"

        fun copyIntent(context: Context, uris: List<Uri>, allowHandled: Boolean): Intent =
            Intent(context, ShareCopyService::class.java).apply {
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                putExtra(EXTRA_ALLOW_HANDLED, allowHandled)
            }
    }
}
