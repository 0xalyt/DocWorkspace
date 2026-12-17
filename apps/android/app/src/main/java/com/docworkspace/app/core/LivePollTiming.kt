package com.docworkspace.app.core

/** Timing contract for foreground root-fingerprint long-polls. */
object LivePollTiming {
    const val WAIT_MS = 8_000L
    private const val LONG_POLL_COMPLETE_SLACK_MS = 500L
    private const val FAILURE_STEP_MS = 1_000L
    private const val FAILURE_MAX_MS = 5_000L

    /**
     * Older hosts do not know `since`/`wait_ms` and answer as fast as the
     * network allows. Anything before the requested long-poll could plausibly
     * have completed therefore still pays the old quiet delay after the
     * response; only a genuine full wait may be reissued immediately. This
     * matters on high-latency private networks, where even an unsupported host
     * can take more than a second to answer and a naive “slow means supported”
     * test would keep the radio continuously busy.
     */
    fun unchangedDelayMs(elapsedMs: Long, fallbackMs: Long): Long {
        if (elapsedMs >= WAIT_MS - LONG_POLL_COMPLETE_SLACK_MS) return 0
        return fallbackMs
    }

    fun failureDelayMs(consecutiveFailures: Int): Long =
        (consecutiveFailures.coerceAtLeast(1) * FAILURE_STEP_MS).coerceAtMost(FAILURE_MAX_MS)
}
