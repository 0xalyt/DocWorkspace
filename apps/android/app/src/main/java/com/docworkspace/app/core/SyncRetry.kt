package com.docworkspace.app.core

/**
 * Bounded retry with exponential backoff.
 *
 * A queued edit is allowed to keep waiting for an unreachable PC indefinitely,
 * but the *attempts* are bounded: after [MAX_AUTO_ATTEMPTS] failed sends the
 * operation becomes `FAILED` and is surfaced as "Needs attention" instead of
 * being retried on every app launch and every WorkManager tick. The original
 * bytes and operation id are untouched, so a manual Retry resumes the same
 * operation rather than creating a second one.
 *
 * Waiting is not failure: a `NOT_SENT` attempt may be retried later for free,
 * but the cap exists so a permanently broken setup (wrong address, revoked
 * token, firewall) stops consuming battery and stops hiding behind a spinner.
 */
object SyncRetry {

    /** Attempts before automatic retries stop and the user is asked to look. */
    const val MAX_AUTO_ATTEMPTS = 8

    private const val BASE_DELAY_MS = 5_000L
    private const val MAX_DELAY_MS = 5 * 60_000L

    /** 5 s, 10 s, 20 s … capped at 5 minutes. */
    fun delayMs(attempts: Int): Long {
        if (attempts <= 0) return 0
        val shift = (attempts - 1).coerceAtMost(10)
        return (BASE_DELAY_MS shl shift).coerceAtMost(MAX_DELAY_MS)
    }

    /** Wall-clock time before which this operation should not be pushed again. */
    fun dueAt(lastAttemptAt: Long, attempts: Int): Long =
        if (lastAttemptAt <= 0) 0 else lastAttemptAt + delayMs(attempts)

    fun exhausted(attempts: Int): Boolean = attempts >= MAX_AUTO_ATTEMPTS
}
