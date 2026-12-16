package com.photoslim.work

import com.photoslim.data.ConversionRecord

/** Pure decision rules for the scanner, kept free of Android so they can be unit-tested. */
object ScanPolicy {

    /** A photo must be at least this old before we touch it (camera may still be writing). */
    const val MIN_AGE_SEC = 3L
    /** An IN_PROGRESS row older than this is from a killed process and may be taken over. */
    const val STALE_IN_PROGRESS_MS = 10 * 60 * 1000L
    const val MAX_ATTEMPTS = 3
    /**
     * Photos younger than this are watched for replacement by the camera. Vivo saves a quick
     * JPEG first and replaces it with the processed one seconds to minutes later.
     */
    const val REDO_WINDOW_SEC = 24 * 60 * 60L
    /** How long a likely quick (unprocessed) Vivo JPEG may wait for its final version. */
    const val QUICK_VERSION_HOLD_SEC = 60L
    /** Retry delays for retryable failures, indexed by attempt number (1-based). */
    private val BACKOFF_MS = longArrayOf(0, 30_000, 120_000, 600_000)

    enum class Decision {
        /** Convert for the first time. */
        PROCESS,
        /** Already converted, but the camera has since replaced the photo: convert again. */
        REDO,
        WAIT,
        SKIP,
    }

    /**
     * @param size MediaStore SIZE now
     * @param modifiedSec MediaStore DATE_MODIFIED now
     */
    fun decide(dateAddedSec: Long, size: Long, modifiedSec: Long, record: ConversionRecord?, nowMs: Long): Decision {
        if (record != null) {
            when (record.status) {
                ConversionRecord.DONE, ConversionRecord.FAILED -> {
                    val recent = nowMs / 1000 - dateAddedSec < REDO_WINDOW_SEC
                    return if (recent && sourceChanged(record, size, modifiedSec)) Decision.REDO else Decision.SKIP
                }
                ConversionRecord.IN_PROGRESS ->
                    if (nowMs - record.updatedAt < STALE_IN_PROGRESS_MS) return Decision.SKIP
                ConversionRecord.PENDING ->
                    if (record.nextAttemptAt > nowMs) return Decision.WAIT
            }
        }
        if (nowMs / 1000 - dateAddedSec < MIN_AGE_SEC) return Decision.WAIT
        return Decision.PROCESS
    }

    /**
     * True if the source no longer matches what was converted. Vivo sets the replaced file's
     * modified time back to capture time, so the size matters as much as the time.
     */
    fun sourceChanged(record: ConversionRecord, size: Long, modifiedSec: Long): Boolean {
        val seenSize = if (record.seenSize != 0L) record.seenSize else record.sourceSize
        if (seenSize != size) return true
        return record.seenModifiedSec != 0L && record.seenModifiedSec != modifiedSec
    }

    /** Hold a first conversion while a quick Vivo JPEG may still be replaced by its final version. */
    fun holdQuickVersion(looksQuick: Boolean, dateAddedSec: Long, nowMs: Long): Boolean =
        looksQuick && nowMs / 1000 - dateAddedSec < QUICK_VERSION_HOLD_SEC

    /**
     * Where the next scan can start (seconds): the oldest photo still needing work, but no later
     * than the start of the redo window. [photos] are (DATE_ADDED, status or null), oldest first.
     */
    fun scanFrom(photos: List<Pair<Long, String?>>, nowMs: Long): Long {
        val oldestOpen = photos.firstOrNull { (_, status) ->
            status != ConversionRecord.DONE && status != ConversionRecord.FAILED
        }?.first ?: Long.MAX_VALUE
        return minOf(oldestOpen, nowMs / 1000 - REDO_WINDOW_SEC)
    }

    /** Whether conversions may run right now. */
    enum class Gate { RUN, PAUSED, SCREEN_ON }

    /** How often to look again while waiting for the screen to turn off (no screen-off broadcast without Reliable mode). */
    const val SCREEN_ON_RECHECK_MS = 60_000L

    /**
     * @param manual the user pressed "Check now": convert regardless of pause and screen.
     */
    fun gate(nowMs: Long, pausedUntil: Long, screenOffOnly: Boolean, screenOn: Boolean, manual: Boolean): Gate = when {
        manual -> Gate.RUN
        pausedUntil > nowMs -> Gate.PAUSED
        screenOffOnly && screenOn -> Gate.SCREEN_ON
        else -> Gate.RUN
    }

    fun backoffMs(attempts: Int): Long = BACKOFF_MS[attempts.coerceIn(0, BACKOFF_MS.size - 1)]

    /** After a retryable failure: retry later, or give up once attempts are used up. */
    fun afterRetryableFailure(attempts: Int): String =
        if (attempts >= MAX_ATTEMPTS) ConversionRecord.FAILED else ConversionRecord.PENDING
}
