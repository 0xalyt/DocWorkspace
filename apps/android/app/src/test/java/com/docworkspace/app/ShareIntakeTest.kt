package com.docworkspace.app

import android.content.Intent
import android.net.Uri
import com.docworkspace.app.core.ShareIntake
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareIntakeTest {
    @Test
    fun singleSendExtractsOneStream() {
        val uri = Uri.parse("content://example/one.pdf")
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri)

        assertEquals(listOf(uri), ShareIntake.streamUris(intent))
    }

    @Test
    fun multipleSendExtractsAllStreamsInOrder() {
        val one = Uri.parse("content://example/one.pdf")
        val two = Uri.parse("content://example/two.jpg")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(
            Intent.EXTRA_STREAM,
            arrayListOf(one, two),
        )

        assertEquals(listOf(one, two), ShareIntake.streamUris(intent))
    }

    @Test
    fun internalCopyIntentExtractsStreamListWithoutSendAction() {
        val one = Uri.parse("content://example/one.pdf")
        val two = Uri.parse("content://example/two.jpg")
        val intent = Intent("com.docworkspace.COPY").putParcelableArrayListExtra(
            Intent.EXTRA_STREAM,
            arrayListOf(one, two),
        )

        assertEquals(listOf(one, two), ShareIntake.streamList(intent))
    }

    @Test
    fun launcherAndTextOnlyIntentsProduceNoFiles() {
        assertEquals(emptyList<Uri>(), ShareIntake.streamUris(Intent(Intent.ACTION_MAIN)))
        assertEquals(
            emptyList<Uri>(),
            ShareIntake.streamUris(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "hello")),
        )
    }
}
