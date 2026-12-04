package com.docworkspace.app

import com.docworkspace.app.core.Delivery
import com.docworkspace.app.core.SyncOutcome
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The regression that produced "Outcome unknown" for an ordinary offline PC:
 * an edit that never left the phone was reported as an ambiguous operation.
 */
class SyncOutcomeTest {

    @Test
    fun refused_connection_means_the_edit_never_left_the_phone() {
        assertEquals(Delivery.NOT_SENT, SyncOutcome.classify(ConnectException("Connection refused")))
    }

    @Test
    fun unknown_host_means_the_edit_never_left_the_phone() {
        assertEquals(Delivery.NOT_SENT, SyncOutcome.classify(UnknownHostException("pc.local")))
    }

    @Test
    fun no_route_means_the_edit_never_left_the_phone() {
        assertEquals(Delivery.NOT_SENT, SyncOutcome.classify(NoRouteToHostException("unreachable")))
    }

    @Test
    fun refused_tls_means_the_edit_never_left_the_phone() {
        assertEquals(Delivery.NOT_SENT, SyncOutcome.classify(SSLHandshakeException("pin mismatch")))
    }

    @Test
    fun a_read_timeout_may_have_landed_and_must_be_queried() {
        assertEquals(Delivery.AMBIGUOUS, SyncOutcome.classify(SocketTimeoutException("timeout")))
    }

    @Test
    fun a_dropped_stream_may_have_landed_and_must_be_queried() {
        assertEquals(Delivery.AMBIGUOUS, SyncOutcome.classify(IOException("unexpected end of stream")))
    }

    @Test
    fun waiting_is_never_described_as_an_unknown_outcome() {
        val message = SyncOutcome.message(applied = 0, conflicts = 0, unknown = 0, waiting = 1, failed = 0)!!
        assertTrue(message, message.contains("Waiting for your PC"))
        assertFalse(message, message.contains("unknown", ignoreCase = true))
        assertTrue(message, message.contains("saved on this device"))
    }

    @Test
    fun an_unconfirmed_result_does_not_claim_the_pc_has_the_edit() {
        val message = SyncOutcome.message(applied = 0, conflicts = 0, unknown = 1, waiting = 0, failed = 0)!!
        assertTrue(message, message.contains("Could not confirm"))
        assertFalse(message, message.contains("saved on PC"))
        assertTrue(message, message.contains("saved on this device"))
    }

    @Test
    fun only_a_confirmed_commit_is_reported_as_saved_on_pc() {
        val message = SyncOutcome.message(applied = 2, conflicts = 0, unknown = 0, waiting = 0, failed = 0)!!
        assertEquals("2 changes saved on PC", message)
    }

    @Test
    fun nothing_to_report_stays_silent() {
        assertNull(SyncOutcome.message(0, 0, 0, 0, 0))
    }

    @Test
    fun failed_operations_point_at_the_diagnostics_surface() {
        val message = SyncOutcome.message(applied = 0, conflicts = 0, unknown = 0, waiting = 0, failed = 1)!!
        assertTrue(message, message.contains("Sync details"))
    }

    @Test
    fun every_queued_state_has_a_plain_language_stage() {
        assertEquals("Waiting to send", SyncOutcome.stage("QUEUED"))
        assertEquals("Sending to your PC", SyncOutcome.stage("SYNCING"))
        assertEquals("PC confirmed; finishing here", SyncOutcome.stage("ACKNOWLEDGED"))
        assertEquals("Sent, result not confirmed", SyncOutcome.stage("UNKNOWN"))
        assertEquals("Needs attention", SyncOutcome.stage("FAILED"))
    }
}
