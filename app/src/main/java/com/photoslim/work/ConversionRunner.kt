package com.photoslim.work

import android.content.Context
import android.util.Log
import com.photoslim.convert.Converter
import com.photoslim.data.AppDatabase
import com.photoslim.data.ConversionRecord
import com.photoslim.media.CameraSource
import com.photoslim.media.CollisionNamer
import com.photoslim.media.OutputPublisher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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

            // NonCancellable: once encoding starts, the HEIC may get published, so the record
            // must be written even if the worker is stopped (e.g. a thermal job stop).
            withContext(NonCancellable + Dispatchers.IO) { convertAndRecord(photo, options, claimed, force) }
        }

    private suspend fun convertAndRecord(
        photo: CameraSource.Photo,
        options: Converter.Options,
        claimed: ConversionRecord,
        force: Boolean,
    ): Converter.Outcome? {
            // A retry after process death may find the HEIC was already published before the
            // record was updated. Adopt it instead of creating a duplicate.
            if (!force && claimed.attempts > 1) {
                val existing = OutputPublisher.findPublished(app.contentResolver, CollisionNamer.heicName(photo.displayName))
                if (existing != null) {
                    Log.i(TAG, "${photo.displayName}: output already published, adopting ${existing.displayName}")
                    dao.update(
                        claimed.copy(
                            status = ConversionRecord.DONE,
                            outputName = existing.displayName,
                            outputUri = existing.uri.toString(),
                            outputSize = existing.size,
                            notes = "Recovered after interruption",
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                    return null
                }
            }

            val outcome = converter.convert(photo, options)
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
            return outcome
    }

    companion object {
        private const val TAG = Converter.TAG
        /** Process-wide: the debug screen and the worker share it. */
        private val lock = Mutex()
    }
}
