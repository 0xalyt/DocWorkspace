package com.docworkspace.app.core

import android.content.Intent
import android.net.Uri
import android.os.Build

/** Extracts only real file streams from Android share intents; text is not guessed into a document. */
object ShareIntake {
    fun streamUris(intent: Intent?): List<Uri> {
        intent ?: return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> stream(intent)?.let(::listOf).orEmpty()
            Intent.ACTION_SEND_MULTIPLE -> streams(intent)
            else -> emptyList()
        }.distinct()
    }

    private fun stream(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    /** Direct parcelable list extraction for the app's internal copy-service intent. */
    fun streamList(intent: Intent?): List<Uri> {
        intent ?: return emptyList()
        return streams(intent).distinct()
    }

    private fun streams(intent: Intent): List<Uri> =
        (
            if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            }
            ).orEmpty().filterNotNull()
}
