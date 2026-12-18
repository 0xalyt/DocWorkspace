package com.docworkspace.app

import com.docworkspace.app.net.HostApiClientFactory
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class HostApiClientFactoryTest {
    @Test
    fun clientsAreReusedOnlyForTheSamePinAndTimeouts() {
        val fingerprint = "aa".repeat(32)
        val first = HostApiClientFactory.client(fingerprint, 1000, 2000)
        val second = HostApiClientFactory.client(fingerprint.uppercase(), 1000, 2000)
        val differentTimeout = HostApiClientFactory.client(fingerprint, 1500, 2000)
        val differentPin = HostApiClientFactory.client("bb".repeat(32), 1000, 2000)

        assertSame(first, second)
        assertNotSame(first, differentTimeout)
        assertNotSame(first, differentPin)
    }
}
