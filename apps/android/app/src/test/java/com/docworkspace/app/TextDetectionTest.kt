package com.docworkspace.app

import com.docworkspace.app.core.TextDetection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextDetectionTest {
    @Test
    fun utf8TextWithUnicodeAndWhitespaceIsEditableEvidence() {
        assertTrue(TextDetection.isUtf8Text("line one\nline two — café\tend".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun emptyAndExtensionIndependentTextIsText() {
        assertTrue(TextDetection.isUtf8Text(ByteArray(0)))
        assertTrue(TextDetection.isUtf8Text("#!/bin/sh\necho hello\n".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun malformedUtf8AndBinaryControlsAreNotText() {
        assertFalse(TextDetection.isUtf8Text(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x61)))
        assertFalse(TextDetection.isUtf8Text(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x61)))
        assertFalse(TextDetection.isUtf8Text(byteArrayOf(0x61, 0x00, 0x62)))
    }
}
