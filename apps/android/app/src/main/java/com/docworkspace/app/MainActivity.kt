package com.docworkspace.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.docworkspace.app.data.Repository
import com.docworkspace.app.ui.AppController
import com.docworkspace.app.core.ShareIntake
import com.docworkspace.app.ui.DocWorkspaceApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MainActivity : ComponentActivity() {
    private var skipFirstResumeRefresh = false

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val controller = appController()
        receiveShare(intent)
        setContent { DocWorkspaceApp(controller) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveShare(intent)
    }

    private fun askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("docworkspace", MODE_PRIVATE)
        if (prefs.getBoolean("share_notification_permission_asked", false)) return
        prefs.edit().putBoolean("share_notification_permission_asked", true).apply()
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun receiveShare(intent: Intent?) {
        val uris = ShareIntake.streamUris(intent)
        if (uris.isNotEmpty()) {
            askNotificationPermissionOnce()
            appController().receiveSharedFiles(uris)
        } else if (intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE) {
            appController().shareHadNoFile()
        }
    }

    override fun onResume() {
        super.onResume()
        appController().setForeground(true)
        if (skipFirstResumeRefresh) {
            // Controller startup already refreshes the host and probes the PC.
            // Repeating both in the first onResume doubles the cold-start
            // network work and makes Home discard its first local load.
            skipFirstResumeRefresh = false
        } else {
            appController().checkConnection()
            appController().refreshHost()
        }
    }

    override fun onPause() {
        shared?.setForeground(false)
        super.onPause()
    }

    /**
     * The controller holds only application-scoped state (host, counts, the
     * current tab and the open document) and its own scope, so rotating the
     * device or resizing a foldable keeps the user exactly where they were.
     */
    private fun appController(): AppController = shared ?: synchronized(this) {
        shared ?: AppController(
            repo = Repository.get(applicationContext),
            scope = appScope,
            context = applicationContext,
        ).also {
            it.start()
            shared = it
            skipFirstResumeRefresh = true
        }
    }

    companion object {
        private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        @Volatile
        private var shared: AppController? = null
    }
}
