package com.docworkspace.app.core

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Whether a failed push can possibly have reached the PC.
 *
 * This distinction is the whole difference between "waiting for your PC" and
 * "outcome unknown". If the socket was never opened — connection refused, host
 * not found, no route, TLS refused — the bytes did not leave this phone, so the
 * edit is simply still waiting. Only a request that may have been delivered
 * needs an OpQuery to settle it.
 */
enum class Delivery {
    NOT_SENT,
    AMBIGUOUS,
}

object SyncOutcome {

    fun classify(error: Throwable): Delivery = when (error) {
        is ConnectException,
        is UnknownHostException,
        is NoRouteToHostException,
        is SSLException,
        -> Delivery.NOT_SENT

        is SocketTimeoutException,
        is InterruptedIOException,
        -> Delivery.AMBIGUOUS

        is IOException -> Delivery.AMBIGUOUS
        else -> Delivery.NOT_SENT
    }

    /**
     * The one user-facing sentence for a sync run. It is derived only from what
     * actually happened, and it never claims the PC has bytes it has not
     * confirmed.
     */
    fun message(
        applied: Int,
        conflicts: Int,
        unknown: Int,
        waiting: Int,
        failed: Int,
    ): String? = when {
        // Attention outranks success: a mixed run must never read as though
        // everything landed merely because one earlier operation did.
        conflicts > 0 -> "A conflict needs your decision"
        unknown > 0 ->
            "Could not confirm the PC's result yet. Your edit is still saved on this device; " +
                "DocWorkspace will check the same operation again."
        failed > 0 -> "Sync failed. Open Sync details to see why."
        waiting > 0 ->
            "Waiting for your PC. Your edit is saved on this device and will send when the PC is reachable."
        applied > 0 -> "$applied change${if (applied == 1) "" else "s"} saved on PC"
        else -> null
    }

    /** Deletion is a host fact, not loss of the phone's preserved copy. */
    fun removedMessage(deleted: Int): String {
        val files = if (deleted == 1) "1 file is" else "$deleted files are"
        return "$files gone on the PC. No phone copy was deleted."
    }

    /**
     * Combine push and pull outcomes without letting a background filesystem
     * fact replace the explanation of a failed or unconfirmed edit. Local work
     * always takes priority; deletion/refresh news is shown only when there is
     * no more important push outcome to explain.
     */
    fun combinedMessage(
        pushMessage: String?,
        applied: Int,
        pulledUpdated: Int,
        pulledDeleted: Int,
        pullFailed: Int,
        pushAttention: Boolean = false,
    ): String? = when {
        applied > 0 && pulledUpdated > 0 && !pushAttention ->
            "$applied sent to PC · $pulledUpdated updated from PC"
        pushMessage != null -> pushMessage
        pulledUpdated > 0 -> "$pulledUpdated updated from PC"
        pulledDeleted > 0 -> removedMessage(pulledDeleted)
        pullFailed > 0 -> "Some files could not be checked. Retry when the PC is reachable."
        else -> null
    }

    /** A clean sync does not erase an older unresolved decision. */
    fun conflictReminder(conflictCount: Int): String? = when {
        conflictCount <= 0 -> null
        conflictCount == 1 -> "1 document still needs your decision in Review."
        else -> "$conflictCount documents still need your decision in Review."
    }

    /** Plain-language stage for the diagnostics list. */
    fun stage(state: String): String = when (state) {
        "QUEUED" -> "Waiting to send"
        "SYNCING" -> "Sending to your PC"
        "ACKNOWLEDGED" -> "PC confirmed; finishing here"
        "UNKNOWN" -> "Sent, result not confirmed"
        "FAILED" -> "Needs attention"
        else -> state
    }
}
