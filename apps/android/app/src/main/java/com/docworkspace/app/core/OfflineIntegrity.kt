package com.docworkspace.app.core

/** Physical truth about bytes a cache row claims are still on the phone. */
enum class OfflineIntegrity {
    READY,
    MISSING,
    INCOMPLETE,
    SIZE_MISMATCH,
    HASH_MISMATCH;

    companion object {
        fun inspect(filePresent: Boolean, actualBytes: Long, recordedBytes: Long, hashMatches: Boolean? = null): OfflineIntegrity = when {
            !filePresent -> MISSING
            recordedBytes >= 0 && actualBytes < recordedBytes -> INCOMPLETE
            recordedBytes >= 0 && actualBytes != recordedBytes -> SIZE_MISMATCH
            hashMatches == false -> HASH_MISMATCH
            else -> READY
        }
    }
}
