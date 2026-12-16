package com.docworkspace.app

import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.RemoteAccessStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteAccessStoreTest {
    @Test
    fun proofIsPerHostAndClearsOnUnpair() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = RemoteAccessStore(context)
        store.clear("host-a")
        store.clear("host-b")

        store.record("host-a", "https://pc.tailnet.ts.net:47821", at = 1234)
        store.record("host-b", "https://10.8.0.2:47821", at = 5678)

        assertEquals("https://pc.tailnet.ts.net:47821", store.proof("host-a")?.route)
        assertEquals(1234L, store.proof("host-a")?.verifiedAt)
        assertEquals("https://10.8.0.2:47821", store.proof("host-b")?.route)

        store.clear("host-a")
        assertNull(store.proof("host-a"))
        assertEquals("https://10.8.0.2:47821", store.proof("host-b")?.route)
        store.clear("host-b")
    }
}
