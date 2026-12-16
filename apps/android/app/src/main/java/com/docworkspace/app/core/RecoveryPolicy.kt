package com.docworkspace.app.core

/** Mirrors the host snapshot boundary so destructive copy never promises recovery the PC cannot provide. */
object RecoveryPolicy {
    const val SNAPSHOT_MAX_BYTES: Long = 8L * 1024 * 1024

    fun snapshotEligible(sizeBytes: Long): Boolean = sizeBytes in 1..SNAPSHOT_MAX_BYTES
}
