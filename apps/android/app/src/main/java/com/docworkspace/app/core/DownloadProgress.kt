package com.docworkspace.app.core

/** Durable identity and byte count for one resumable large download. */
internal data class LargeDownloadProgress(
    val confirmedBytes: Long,
    val size: Long,
    val rev: Long,
    val contentHash: String,
    val sha256: String,
)

/**
 * One-line tab-separated format. Hashes are hexadecimal, so tabs cannot appear
 * inside fields. A malformed line is never interpreted optimistically: losing
 * progress is acceptable; resuming the wrong bytes is not.
 */
internal object DownloadProgressCodec {
    fun encode(progress: LargeDownloadProgress): String = listOf(
        "v1",
        progress.confirmedBytes.toString(),
        progress.size.toString(),
        progress.rev.toString(),
        progress.contentHash,
        progress.sha256,
    ).joinToString("\t")

    fun decode(line: String): LargeDownloadProgress? {
        val parts = line.trim().split('\t')
        if (parts.size != 6 || parts[0] != "v1") return null
        val confirmed = parts[1].toLongOrNull() ?: return null
        val size = parts[2].toLongOrNull() ?: return null
        val rev = parts[3].toLongOrNull() ?: return null
        if (confirmed < 0 || confirmed > size || size < 0 || rev < 0) return null
        if (parts[4].isBlank() || parts[5].length != 64) return null
        return LargeDownloadProgress(
            confirmedBytes = confirmed,
            size = size,
            rev = rev,
            contentHash = parts[4],
            sha256 = parts[5],
        )
    }
}
