package com.photoslim.work

import android.content.Context
import android.net.Uri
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

    enum class Mode {
        /** First conversion found by a scan. */
        NEW,
        /** The camera replaced the source after it was converted: redo, overwriting the HEIC. */
        REDO,
        /** Tapped on the debug screen: convert regardless of history. */
        MANUAL,
    }

    private val app = context.applicationContext
    private val dao = AppDatabase.get(app).conversions()
    private val converter = Converter(app)

    /** @return the outcome, or null if the photo was already handled or is being handled. */
    suspend fun run(photo: CameraSource.Photo, options: Converter.Options, mode: Mode = Mode.NEW): Converter.Outcome? =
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
            val claimed = dao.claim(candidate, now, now - ScanPolicy.STALE_IN_PROGRESS_MS, force = mode != Mode.NEW)
                ?: return@withLock null

            // NonCancellable: once encoding starts, the HEIC may get published, so the record
            // must be written even if the worker is stopped (e.g. a thermal job stop).
            withContext(NonCancellable + Dispatchers.IO) { convertAndRecord(photo, options, claimed, mode) }
        }

    private suspend fun convertAndRecord(
        photo: CameraSource.Photo,
        options: Converter.Options,
        claimed: ConversionRecord,
        mode: Mode,
    ): Converter.Outcome? {
        // Fingerprint of the source as converted: a later change means the camera replaced it.
        val fingerprinted = claimed.copy(seenSize = photo.size, seenModifiedSec = photo.dateModifiedSec)

        // A first conversion retried after process death may find its HEIC was published
        // before the record was updated. Adopt it instead of creating a duplicate.
        if (mode == Mode.NEW && claimed.outputUri == null && claimed.attempts > 1) {
            val existing = OutputPublisher.findPublished(app.contentResolver, CollisionNamer.heicName(photo.displayName))
            if (existing != null) {
                Log.i(TAG, "${photo.displayName}: output already published, adopting ${existing.displayName}")
                dao.update(
                    fingerprinted.copy(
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

        // Any earlier HEIC of this photo is overwritten in place, never duplicated.
        val replaceUri = claimed.outputUri?.let(Uri::parse)
        val outcome = converter.convert(photo, options, replaceUri)
        val done = System.currentTimeMillis()
        val record = when (outcome) {
            is Converter.Outcome.Success -> {
                val notes = buildList {
                    if (mode == Mode.REDO) add("Re-converted: the camera finished processing this photo")
                    addAll(outcome.notes)
                }
                fingerprinted.copy(
                    status = ConversionRecord.DONE,
                    sourceSize = outcome.sourceBytes,
                    outputName = outcome.outputName,
                    outputUri = outcome.outputUri,
                    outputSize = outcome.outputBytes,
                    notes = notes.joinToString("\n").ifBlank { null },
                    error = null,
                    revisions = claimed.revisions + if (mode == Mode.REDO) 1 else 0,
                    updatedAt = done,
                )
            }
            is Converter.Outcome.Failure -> {
                val status = if (outcome.retryable) ScanPolicy.afterRetryableFailure(claimed.attempts)
                else ConversionRecord.FAILED
                Log.w(TAG, "${photo.displayName}: ${outcome.reason} -> $status (attempt ${claimed.attempts})")
                fingerprinted.copy(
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
