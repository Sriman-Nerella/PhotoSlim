package com.photoslim.work

import com.photoslim.data.ConversionRecord
import com.photoslim.work.ScanPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class ScanPolicyTest {

    private val now = 1_800_000_000_000L
    private val oldPhoto = now / 1000 - 60

    private fun rec(status: String, updatedAt: Long = now, nextAttemptAt: Long = 0, attempts: Int = 1) =
        ConversionRecord(
            sourceId = 1, sourceName = "IMG.jpg", sourceSize = 10, sourceDateAddedSec = oldPhoto,
            status = status, attempts = attempts, nextAttemptAt = nextAttemptAt, detectedAt = now, updatedAt = updatedAt,
        )

    @Test fun newSettledPhotoIsProcessed() = assertEquals(Decision.PROCESS, ScanPolicy.decide(oldPhoto, null, now))

    @Test fun justCapturedPhotoWaits() = assertEquals(Decision.WAIT, ScanPolicy.decide(now / 1000 - 1, null, now))

    @Test fun finishedPhotosAreNeverRedone() {
        assertEquals(Decision.SKIP, ScanPolicy.decide(oldPhoto, rec(ConversionRecord.DONE), now))
        assertEquals(Decision.SKIP, ScanPolicy.decide(oldPhoto, rec(ConversionRecord.FAILED), now))
    }

    @Test fun inProgressIsSkippedUntilStale() {
        assertEquals(Decision.SKIP, ScanPolicy.decide(oldPhoto, rec(ConversionRecord.IN_PROGRESS, updatedAt = now - 60_000), now))
        val stale = now - ScanPolicy.STALE_IN_PROGRESS_MS - 1
        assertEquals(Decision.PROCESS, ScanPolicy.decide(oldPhoto, rec(ConversionRecord.IN_PROGRESS, updatedAt = stale), now))
    }

    @Test fun pendingRespectsBackoff() {
        assertEquals(Decision.WAIT, ScanPolicy.decide(oldPhoto, rec(ConversionRecord.PENDING, nextAttemptAt = now + 1000), now))
        assertEquals(Decision.PROCESS, ScanPolicy.decide(oldPhoto, rec(ConversionRecord.PENDING, nextAttemptAt = now - 1), now))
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
