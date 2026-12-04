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
        applied > 0 -> "$applied change${if (applied == 1) "" else "s"} saved on PC"
        conflicts > 0 -> "A conflict needs your decision"
        unknown > 0 ->
            "Could not confirm the PC's result yet. Your edit is still saved on this device; " +
                "DocWorkspace will check the same operation again."
        failed > 0 -> "Sync failed. Open Sync details to see why."
        waiting > 0 ->
            "Waiting for your PC. Your edit is saved on this device and will send when the PC is reachable."
        else -> null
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
