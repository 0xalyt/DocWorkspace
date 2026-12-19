package com.docworkspace.app.core

/** What the Home status line should say, in priority order. */
data class HomeStatus(
    val title: String,
    val body: String,
    val tone: Tone,
    /** null when there is nothing to fix. */
    val action: HomeAction?,
)

/**
 * The one thing the home screen offers. `RECONNECT` is separate from `SYNC`
 * because when the PC is unreachable a sync attempt can only fail the same way:
 * the honest action is to look for the computer again and say so.
 */
enum class HomeAction { SYNC, RECONNECT, REVIEW, SETTINGS }

data class HomeSignals(
    val checking: Boolean,
    val connected: Boolean,
    val pending: Int,
    val conflicts: Int,
    val failed: Int,
    val paused: Boolean,
    val lastSyncLabel: String?,
    val accessRefused: Boolean = false,
    val certificateRefused: Boolean = false,
)

/**
 * One truth for the most important sentence in the app. Conflicts outrank
 * everything, then trust failures, failed work, a lost connection and queued
 * edits. A calm workspace says so without inventing statistics.
 */
object HomeSummary {

    fun of(signals: HomeSignals): HomeStatus {
        val sync = signals.lastSyncLabel?.let { " Last checked $it." } ?: ""
        return when {
            signals.conflicts > 0 -> HomeStatus(
                title = if (signals.conflicts == 1) "One document needs your decision"
                else "${signals.conflicts} documents need your decision",
                body = "Both versions are kept. Nothing was merged or overwritten.",
                tone = Tone.WARNING,
                action = HomeAction.REVIEW,
            )

            signals.certificateRefused -> HomeStatus(
                title = "PC certificate does not match",
                body = "DocWorkspace stopped before trusting this network. Your documents stay on the PC and this phone.",
                tone = Tone.DANGER,
                action = HomeAction.SETTINGS,
            )

            signals.accessRefused -> HomeStatus(
                title = "This phone was refused",
                body = "The PC no longer accepts this phone's pairing. Local copies and drafts stay saved here.",
                tone = Tone.DANGER,
                action = HomeAction.SETTINGS,
            )

            signals.failed > 0 -> HomeStatus(
                title = if (signals.failed == 1) "One change could not be sent"
                else "${signals.failed} changes could not be sent",
                body = "They are still saved on this phone. Open Sync details to see why.",
                tone = Tone.DANGER,
                action = HomeAction.SETTINGS,
            )

            signals.paused -> HomeStatus(
                title = "Automatic sync is paused",
                body = "Your edits stay saved here until you resume sync in Settings.",
                tone = Tone.INFO,
                action = HomeAction.SETTINGS,
            )

            signals.checking -> HomeStatus(
                title = "Checking your PC…",
                body = "Looking for a secure connection to your computer.",
                tone = Tone.MUTED,
                action = null,
            )

            !signals.connected -> HomeStatus(
                title = "Your PC is not reachable",
                body = "Documents you kept offline still open. Edits stay saved here and are sent when it returns.",
                tone = Tone.WARNING,
                action = HomeAction.RECONNECT,
            )

            signals.pending > 0 -> HomeStatus(
                title = if (signals.pending == 1) "One change is waiting for your PC"
                else "${signals.pending} changes are waiting for your PC",
                body = "Saved on this phone first. They will be confirmed here." + sync,
                tone = Tone.INFO,
                action = HomeAction.SYNC,
            )

            else -> HomeStatus(
                title = "Everything is in step",
                body = if (sync.isNotEmpty()) sync.trim() else "Your PC and this phone agree.",
                tone = Tone.SUCCESS,
                action = null,
            )
        }
    }
}
