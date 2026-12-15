package com.docworkspace.app.core

/**
 * Foreground host probes. Android network callbacks cannot see a host process
 * stopping or starting on the same network, so connection truth needs a small
 * periodic authenticated probe while the app is open. Pending work gets the
 * tightest cadence because it is the case where waiting is visible data risk.
 */
object ProbeSchedule {
    const val ONLINE_MS = 30_000L
    const val OFFLINE_PENDING_MS = 8_000L
    const val OFFLINE_IDLE_MS = 15_000L

    fun foregroundDelayMs(online: Boolean, pendingCount: Int): Long = when {
        online -> ONLINE_MS
        pendingCount > 0 -> OFFLINE_PENDING_MS
        else -> OFFLINE_IDLE_MS
    }

    /** An active sync is already exercising the host; a probe then adds nothing. */
    fun shouldProbe(syncing: Boolean): Boolean = !syncing
}
