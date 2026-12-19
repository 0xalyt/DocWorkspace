package com.docworkspace.app

import com.docworkspace.app.core.OfflineIntegrity
import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineIntegrityTest {
    @Test
    fun inspectDistinguishesMissingIncompleteAndReadyCopies() {
        assertEquals(OfflineIntegrity.MISSING, OfflineIntegrity.inspect(false, 0, 12))
        assertEquals(OfflineIntegrity.INCOMPLETE, OfflineIntegrity.inspect(true, 8, 12))
        assertEquals(OfflineIntegrity.SIZE_MISMATCH, OfflineIntegrity.inspect(true, 13, 12))
        assertEquals(OfflineIntegrity.READY, OfflineIntegrity.inspect(true, 12, 12))
        assertEquals(OfflineIntegrity.READY, OfflineIntegrity.inspect(true, 12, -1))
        assertEquals(OfflineIntegrity.HASH_MISMATCH, OfflineIntegrity.inspect(true, 12, 12, hashMatches = false))
        assertEquals(OfflineIntegrity.READY, OfflineIntegrity.inspect(true, 12, 12, hashMatches = true))
        assertEquals(OfflineIntegrity.INCOMPLETE, OfflineIntegrity.inspect(true, 8, 12, hashMatches = false))
    }
}
