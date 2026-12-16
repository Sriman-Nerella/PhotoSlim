package com.photoslim.work

import com.photoslim.data.ConversionRecord
import com.photoslim.work.ScanPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPolicyTest {

    private val now = 1_800_000_000_000L
    private val oldPhoto = now / 1000 - 60

    private val size = 1_000_000L
    private val mod = oldPhoto

    private fun rec(
        status: String,
        updatedAt: Long = now,
        nextAttemptAt: Long = 0,
        attempts: Int = 1,
        seenSize: Long = size,
        seenMod: Long = mod,
    ) = ConversionRecord(
        sourceId = 1, sourceName = "IMG.jpg", sourceSize = size, sourceDateAddedSec = oldPhoto,
        status = status, attempts = attempts, nextAttemptAt = nextAttemptAt, detectedAt = now, updatedAt = updatedAt,
        seenSize = seenSize, seenModifiedSec = seenMod,
    )

    private fun decide(r: ConversionRecord?, added: Long = oldPhoto, sz: Long = size, m: Long = mod) =
        ScanPolicy.decide(added, sz, m, r, now)

    @Test fun newSettledPhotoIsProcessed() = assertEquals(Decision.PROCESS, decide(null))

    @Test fun justCapturedPhotoWaits() = assertEquals(Decision.WAIT, decide(null, added = now / 1000 - 1))

    @Test fun unchangedFinishedPhotosAreNotRedone() {
        assertEquals(Decision.SKIP, decide(rec(ConversionRecord.DONE)))
        assertEquals(Decision.SKIP, decide(rec(ConversionRecord.FAILED)))
    }

    /** Real case: Vivo replaced a 0.7 MB quick JPEG with the 5.7 MB processed one, same row. */
    @Test fun cameraReplacedSourceIsRedone() {
        assertEquals(Decision.REDO, decide(rec(ConversionRecord.DONE, seenSize = 697_655), sz = 5_737_450))
        assertEquals(Decision.REDO, decide(rec(ConversionRecord.FAILED, seenSize = 697_655), sz = 5_737_450))
        assertEquals(Decision.REDO, decide(rec(ConversionRecord.DONE), m = mod + 5))
    }

    @Test fun legacyRowsCompareSourceSize() {
        val legacy = rec(ConversionRecord.DONE, seenSize = 0, seenMod = 0)
        assertEquals(Decision.SKIP, decide(legacy))
        assertEquals(Decision.REDO, decide(legacy, sz = size + 1))
    }

    @Test fun oldPhotosAreNotRedone() {
        val dayOld = now / 1000 - ScanPolicy.REDO_WINDOW_SEC - 1
        assertEquals(Decision.SKIP, decide(rec(ConversionRecord.DONE, seenSize = 1), added = dayOld))
    }

    @Test fun quickVersionHoldExpires() {
        assertTrue(ScanPolicy.holdQuickVersion(true, now / 1000 - 10, now))
        assertFalse(ScanPolicy.holdQuickVersion(true, now / 1000 - ScanPolicy.QUICK_VERSION_HOLD_SEC, now))
        assertFalse(ScanPolicy.holdQuickVersion(false, now / 1000 - 10, now))
    }

    @Test fun inProgressIsSkippedUntilStale() {
        assertEquals(Decision.SKIP, decide(rec(ConversionRecord.IN_PROGRESS, updatedAt = now - 60_000)))
        val stale = now - ScanPolicy.STALE_IN_PROGRESS_MS - 1
        assertEquals(Decision.PROCESS, decide(rec(ConversionRecord.IN_PROGRESS, updatedAt = stale)))
    }

    @Test fun gateHonoursPauseScreenAndManual() {
        assertEquals(ScanPolicy.Gate.RUN, ScanPolicy.gate(now, 0, screenOffOnly = true, screenOn = false, manual = false))
        assertEquals(ScanPolicy.Gate.SCREEN_ON, ScanPolicy.gate(now, 0, screenOffOnly = true, screenOn = true, manual = false))
        assertEquals(ScanPolicy.Gate.RUN, ScanPolicy.gate(now, 0, screenOffOnly = false, screenOn = true, manual = false))
        assertEquals(ScanPolicy.Gate.PAUSED, ScanPolicy.gate(now, now + 1, screenOffOnly = false, screenOn = false, manual = false))
        assertEquals(ScanPolicy.Gate.PAUSED, ScanPolicy.gate(now, Long.MAX_VALUE, screenOffOnly = true, screenOn = true, manual = false))
        assertEquals(ScanPolicy.Gate.RUN, ScanPolicy.gate(now, now - 1, screenOffOnly = false, screenOn = false, manual = false))
        assertEquals(ScanPolicy.Gate.RUN, ScanPolicy.gate(now, Long.MAX_VALUE, screenOffOnly = true, screenOn = true, manual = true))
    }

    @Test fun scanWindowStopsAtOldestUnfinishedPhoto() {
        val day = ScanPolicy.REDO_WINDOW_SEC
        val nowSec = now / 1000
        val done = ConversionRecord.DONE
        // Everything finished: start at the redo window.
        assertEquals(nowSec - day, ScanPolicy.scanFrom(listOf(nowSec - 3 * day to done, nowSec - 10 to done), now))
        // An unconverted photo two days old keeps the window open from there.
        assertEquals(nowSec - 2 * day, ScanPolicy.scanFrom(listOf(nowSec - 3 * day to done, nowSec - 2 * day to null), now))
        assertEquals(nowSec - 2 * day, ScanPolicy.scanFrom(listOf(nowSec - 2 * day to ConversionRecord.PENDING), now))
        // Permanently failed photos do not hold it back.
        assertEquals(nowSec - day, ScanPolicy.scanFrom(listOf(nowSec - 2 * day to ConversionRecord.FAILED), now))
        assertEquals(nowSec - day, ScanPolicy.scanFrom(emptyList(), now))
    }

    @Test fun pendingRespectsBackoff() {
        assertEquals(Decision.WAIT, decide(rec(ConversionRecord.PENDING, nextAttemptAt = now + 1000)))
        assertEquals(Decision.PROCESS, decide(rec(ConversionRecord.PENDING, nextAttemptAt = now - 1)))
    }

    @Test fun retryableFailuresGiveUpAfterMaxAttempts() {
        assertEquals(ConversionRecord.PENDING, ScanPolicy.afterRetryableFailure(1))
        assertEquals(ConversionRecord.PENDING, ScanPolicy.afterRetryableFailure(ScanPolicy.MAX_ATTEMPTS - 1))
        assertEquals(ConversionRecord.FAILED, ScanPolicy.afterRetryableFailure(ScanPolicy.MAX_ATTEMPTS))
    }

    @Test fun backoffGrows() {
        assert(ScanPolicy.backoffMs(1) < ScanPolicy.backoffMs(2))
        assert(ScanPolicy.backoffMs(2) < ScanPolicy.backoffMs(3))
        assertEquals(ScanPolicy.backoffMs(3), ScanPolicy.backoffMs(99))
    }
}
