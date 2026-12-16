package com.photoslim.work

import android.content.Context
import android.net.Uri
import android.util.Log
import com.photoslim.convert.Converter
import com.photoslim.convert.HeicCapability
import com.photoslim.data.AppDatabase
import com.photoslim.data.ConversionRecord
import com.photoslim.data.Settings
import com.photoslim.media.CameraSource
import com.photoslim.util.Permissions
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The scan itself, shared by [ScanWorker] (WorkManager) and the Reliable-mode WatchService.
 * Finds camera JPEGs added since the watermark with no finished record, checks each is
 * fully written, and converts them one by one. Scans never overlap within the process.
 */
object Scanner {

    private const val TAG = "PhotoSlim"
    private const val MAX_ROUNDS = 10
    private const val STABILITY_WINDOW_MS = 1_500L

    /** [retryInMs] is set when some photo should be looked at again later. */
    data class Result(val converted: Int, val failed: Int, val retryInMs: Long?)

    private val lock = Mutex()
    @Volatile private var capability: HeicCapability.Info? = null

    suspend fun scan(context: Context, reason: String): Result = lock.withLock {
        val ctx = context.applicationContext
        val settings = Settings(ctx)
        if (!settings.autoConvert) return@withLock Result(0, 0, null)
        if (!Permissions.hasFullImageAccess(ctx)) {
            finish(settings, "Skipped ($reason): no full photo access")
            return@withLock Result(0, 0, null)
        }
        val cap = capability ?: HeicCapability.detect().also { capability = it }
        if (!cap.supported) {
            // Report the limitation; never mark photos failed or fall back to another format.
            finish(settings, "Skipped ($reason): ${cap.kind}")
            return@withLock Result(0, 0, null)
        }
        if (settings.watermarkSec == 0L) settings.watermarkSec = System.currentTimeMillis() / 1000

        val dao = AppDatabase.get(ctx).conversions()
        val runner = ConversionRunner(ctx)
        val options = Converter.Options(quality = settings.quality, preserveGps = settings.preserveGps)
        var converted = 0
        var failed = 0
        var waitMs = Long.MAX_VALUE

        // Repeat while work is found: more photos may arrive during a batch.
        for (round in 0 until MAX_ROUNDS) {
            val now = System.currentTimeMillis()
            val photos = CameraSource.since(ctx.contentResolver, settings.watermarkSec)
            if (photos.isEmpty()) break
            val records = dao.getAll(photos.map { it.id }).associateBy { it.sourceId }

            val ready = ArrayList<CameraSource.Photo>()
            for (p in photos) {
                when (ScanPolicy.decide(p.dateAddedSec, records[p.id], now)) {
                    ScanPolicy.Decision.PROCESS -> ready += p
                    ScanPolicy.Decision.WAIT -> waitMs = minOf(waitMs, retryDelay(p, records[p.id], now))
                    ScanPolicy.Decision.SKIP -> Unit
                }
            }
            if (ready.isEmpty()) break

            // Size must be stable across a short interval (camera may still be writing).
            val before = ready.associate { it.id to CameraSource.fileSize(ctx.contentResolver, it.uri) }
            delay(STABILITY_WINDOW_MS)
            for (p in ready) {
                val size = CameraSource.fileSize(ctx.contentResolver, p.uri)
                if (size == null || size == 0L || size != before[p.id]) {
                    waitMs = minOf(waitMs, 5_000)
                    continue
                }
                when (val outcome = runner.run(p.copy(size = size), options)) {
                    is Converter.Outcome.Success -> converted++
                    is Converter.Outcome.Failure -> {
                        failed++
                        val rec = dao.get(p.id)
                        if (rec?.status == ConversionRecord.PENDING) {
                            waitMs = minOf(waitMs, rec.nextAttemptAt - System.currentTimeMillis())
                        }
                        Log.w(TAG, "${p.displayName}: ${outcome.reason}")
                    }
                    null -> Unit // claimed elsewhere
                }
            }
        }

        val retry = if (waitMs == Long.MAX_VALUE) null else waitMs.coerceAtLeast(5_000)
        finish(settings, "Scan ($reason): $converted converted, $failed failed" +
            (retry?.let { ", retry in ${it / 1000}s" } ?: ""))
        Result(converted, failed, retry)
    }

    /**
     * True when every changed URI is one of our own published HEICs. Publishing output
     * fires the same MediaStore notifications as a new camera photo; those need no scan.
     */
    suspend fun onlyOwnOutput(context: Context, uris: Collection<Uri>): Boolean {
        if (uris.isEmpty()) return false
        val strings = uris.map { it.toString() }
        if (strings.any { it.substringAfterLast('/').toLongOrNull() == null }) return false
        return AppDatabase.get(context).conversions().countByOutputUri(strings) == strings.toSet().size
    }

    private fun retryDelay(p: CameraSource.Photo, rec: ConversionRecord?, now: Long): Long =
        if (rec?.status == ConversionRecord.PENDING && rec.nextAttemptAt > now) rec.nextAttemptAt - now
        else (p.dateAddedSec + ScanPolicy.MIN_AGE_SEC) * 1000 - now

    private fun finish(settings: Settings, summary: String) {
        Log.i(TAG, summary)
        settings.lastScanAt = System.currentTimeMillis()
        settings.lastScanSummary = summary
    }
}
