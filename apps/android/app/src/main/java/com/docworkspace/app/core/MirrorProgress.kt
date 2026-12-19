package com.docworkspace.app.core

/** Share-sync progress is byte progress when bytes are known; file count is only an empty-share fallback. */
object MirrorProgress {
    fun fraction(bytesDone: Long, bytesTotal: Long, filesDone: Int, filesTotal: Int): Float = when {
        bytesTotal > 0 -> (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
        filesTotal > 0 -> (filesDone.toFloat() / filesTotal).coerceIn(0f, 1f)
        else -> 0f
    }

    fun remainingFiles(filesDone: Int, filesTotal: Int): Int = (filesTotal - filesDone).coerceAtLeast(0)

    fun remainingBytes(bytesDone: Long, bytesTotal: Long): Long = (bytesTotal - bytesDone).coerceAtLeast(0)
}
