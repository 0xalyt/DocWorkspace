package com.docworkspace.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The phone's route to its PC is editable, so the parsing has to be strict:
 * anything it accepts is used for a certificate-pinned TLS connection.
 */
class HostAddressTest {
    @Test
    fun addsTheDefaultPortWhenNoneIsGiven() {
        assertEquals("https://garv-pc:47821", HostAddress.parse("garv-pc"))
        assertEquals("https://192.168.71.34:47821", HostAddress.parse("192.168.71.34"))
    }

    @Test
    fun keepsAnExplicitPort() {
        assertEquals("https://192.168.71.34:47830", HostAddress.parse("192.168.71.34:47830"))
        assertEquals(
            "https://garv-pc.tailnet.ts.net:443",
            HostAddress.parse("https://garv-pc.tailnet.ts.net:443"),
        )
    }

    @Test
    fun acceptsTrailingSlashAndSurroundingSpace() {
        assertEquals("https://garv-pc:47821", HostAddress.parse("  https://garv-pc/  "))
    }

    @Test
    fun refusesPlainHttpBecauseEveryRequestIsPinned() {
        assertNull(HostAddress.parse("http://garv-pc:47821"))
    }

    @Test
    fun refusesPathsAndCredentials() {
        assertNull(HostAddress.parse("https://garv-pc:47821/files"))
        assertNull(HostAddress.parse("garv-pc@evil:47821"))
        assertNull(HostAddress.parse("https://  garv-pc:47821"))
    }

    @Test
    fun refusesBadPortsAndEmptyHosts() {
        assertNull(HostAddress.parse("garv-pc:0"))
        assertNull(HostAddress.parse("garv-pc:70000"))
        assertNull(HostAddress.parse("garv-pc:abc"))
        assertNull(HostAddress.parse(":47821"))
        assertNull(HostAddress.parse(""))
    }
}
