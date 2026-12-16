package com.photoslim.work

import com.photoslim.data.ConversionRecord

/** Pure decision rules for the scanner, kept free of Android so they can be unit-tested. */
object ScanPolicy {

    /** A photo must be at least this old before we touch it (camera may still be writing). */
    const val MIN_AGE_SEC = 3L
    /** An IN_PROGRESS row older than this is from a killed process and may be taken over. */
    const val STALE_IN_PROGRESS_MS = 10 * 60 * 1000L
    const val MAX_ATTEMPTS = 3
    /** Retry delays for retryable failures, indexed by attempt number (1-based). */
    private val BACKOFF_MS = longArrayOf(0, 30_000, 120_000, 600_000)

    enum class Decision { PROCESS, WAIT, SKIP }

    fun decide(dateAddedSec: Long, record: ConversionRecord?, nowMs: Long): Decision {
        if (record != null) {
            when (record.status) {
                ConversionRecord.DONE, ConversionRecord.FAILED -> return Decision.SKIP
                ConversionRecord.IN_PROGRESS ->
                    if (nowMs - record.updatedAt < STALE_IN_PROGRESS_MS) return Decision.SKIP
                ConversionRecord.PENDING ->
                    if (record.nextAttemptAt > nowMs) return Decision.WAIT
            }
        }
        if (nowMs / 1000 - dateAddedSec < MIN_AGE_SEC) return Decision.WAIT
        return Decision.PROCESS
    }

    fun backoffMs(attempts: Int): Long = BACKOFF_MS[attempts.coerceIn(0, BACKOFF_MS.size - 1)]

    /** After a retryable failure: retry later, or give up once attempts are used up. */
    fun afterRetryableFailure(attempts: Int): String =
        if (attempts >= MAX_ATTEMPTS) ConversionRecord.FAILED else ConversionRecord.PENDING
}
