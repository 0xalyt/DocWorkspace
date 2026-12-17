package com.docworkspace.app

import com.docworkspace.app.core.SyncIssueCopy
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncIssueCopyTest {
    @Test
    fun legacyAccessDetailsUseTheCurrentPlainExplanation() {
        assertEquals(
            "Windows paused sharing, or this phone no longer has access.",
            SyncIssueCopy.userDetail("this resource is paused or not granted to this device"),
        )
        assertEquals(
            "Windows paused sharing, or this phone no longer has access.",
            SyncIssueCopy.userDetail("Windows paused sharing, or this phone no longer has access"),
        )
    }

    @Test
    fun commonRetryStatesExplainWhatThePersonCanDo() {
        assertEquals(
            "Automatic retries stopped. Tap Retry when you are ready.",
            SyncIssueCopy.userDetail("automatic retries stopped after 8 attempts; tap Retry"),
        )
        assertEquals(
            "Your PC was not reachable when this was last tried.",
            SyncIssueCopy.userDetail("your PC was not reachable (ConnectException)"),
        )
    }

    @Test
    fun unfamiliarDetailsArePreservedAsSentenceCaseWithoutInventingMeaning() {
        assertEquals(
            "A different file with that name already exists.",
            SyncIssueCopy.userDetail("a different file with that name already exists"),
        )
        assertEquals(
            "This change is saved here, but the PC has not confirmed it yet.",
            SyncIssueCopy.userDetail(null),
        )
    }
}
