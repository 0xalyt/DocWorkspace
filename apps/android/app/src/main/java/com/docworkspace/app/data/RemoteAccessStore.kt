package com.docworkspace.app.data

import android.content.Context

/** Last time a private-overlay route proved it could reach the pinned PC. */
data class RemoteAccessProof(
    val route: String,
    val verifiedAt: Long,
)

/**
 * Small per-host proof store. This is not reachability forever; it is evidence
 * that a private-network route genuinely completed an authenticated pinned-TLS
 * probe at a known time.
 */
class RemoteAccessStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("docworkspace_remote_access", Context.MODE_PRIVATE)

    fun proof(hostId: String): RemoteAccessProof? {
        val raw = prefs.getString(hostId, null) ?: return null
        val parts = raw.split('|')
        if (parts.size != 2) return null
        val at = parts[1].toLongOrNull() ?: return null
        return RemoteAccessProof(parts[0], at)
    }

    fun record(hostId: String, route: String, at: Long = System.currentTimeMillis()) {
        prefs.edit().putString(hostId, "$route|$at").apply()
    }

    fun clear(hostId: String) {
        prefs.edit().remove(hostId).apply()
    }
}
