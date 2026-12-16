package com.photoslim.work

import android.content.Context
import android.util.Log
import com.photoslim.convert.Converter
import com.photoslim.data.AppDatabase
import com.photoslim.data.ConversionRecord
import com.photoslim.media.CameraSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Converts one photo and records the result. All conversions in the process go through
 * here, one at a time (a 50 MP bitmap is ~200 MB), and each photo is claimed in the
 * database first so no two runs convert the same photo.
 */
class ConversionRunner(context: Context) {

    private val app = context.applicationContext
    private val dao = AppDatabase.get(app).conversions()
    private val converter = Converter(app)

    /**
     * @param force convert again even if already DONE/FAILED (manual debug conversions).
     * @return the outcome, or null if the photo was already handled or is being handled.
     */
    suspend fun run(photo: CameraSource.Photo, options: Converter.Options, force: Boolean = false): Converter.Outcome? =
        lock.withLock {
            val now = System.currentTimeMillis()
            val candidate = ConversionRecord(
                sourceId = photo.id,
                sourceName = photo.displayName,
                sourceSize = photo.size,
                sourceDateAddedSec = photo.dateAddedSec,
                status = ConversionRecord.PENDING,
                detectedAt = now,
                updatedAt = now,
            )
            val claimed = dao.claim(candidate, now, now - ScanPolicy.STALE_IN_PROGRESS_MS, force) ?: return@withLock null

            val outcome = withContext(Dispatchers.IO) { converter.convert(photo, options) }
            val done = System.currentTimeMillis()
            val record = when (outcome) {
                is Converter.Outcome.Success -> claimed.copy(
                    status = ConversionRecord.DONE,
                    sourceSize = outcome.sourceBytes,
                    outputName = outcome.outputName,
                    outputUri = outcome.outputUri,
                    outputSize = outcome.outputBytes,
                    notes = outcome.notes.joinToString("\n").ifBlank { null },
                    error = null,
                    updatedAt = done,
                )
                is Converter.Outcome.Failure -> {
                    val status = if (outcome.retryable) ScanPolicy.afterRetryableFailure(claimed.attempts)
                    else ConversionRecord.FAILED
                    Log.w(TAG, "${photo.displayName}: ${outcome.reason} -> $status (attempt ${claimed.attempts})")
                    claimed.copy(
                        status = status,
                        error = outcome.reason,
                        nextAttemptAt = done + ScanPolicy.backoffMs(claimed.attempts),
                        updatedAt = done,
                    )
                }
            }
            dao.update(record)
            outcome
        }

    companion object {
        private const val TAG = Converter.TAG
        /** Process-wide: the debug screen and the worker share it. */
        private val lock = Mutex()
    }
}
