package com.docworkspace.app

import com.docworkspace.app.core.ContactRecency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactRecencyTest {
    private val now = 10L * 24 * 60 * 60 * 1000

    @Test
    fun absentOrFutureEvidenceHasNoClaim() {
        assertNull(ContactRecency.label(null, now))
        assertNull(ContactRecency.label(0, now))
        assertNull(ContactRecency.label(now + 1, now))
    }

    @Test
    fun recentContactUsesPlainUnits() {
        assertEquals("Last connected just now.", ContactRecency.label(now - 20_000, now))
        assertEquals("Last connected 1 minute ago.", ContactRecency.label(now - 60_000, now))
        assertEquals("Last connected 17 minutes ago.", ContactRecency.label(now - 17 * 60_000, now))
        assertEquals("Last connected about 1 hour ago.", ContactRecency.label(now - 80 * 60_000, now))
        assertEquals("Last connected about 7 hours ago.", ContactRecency.label(now - 7 * 60 * 60_000, now))
        assertEquals("Last connected 2 days ago.", ContactRecency.label(now - 2 * 24 * 60 * 60_000, now))
    }
}
