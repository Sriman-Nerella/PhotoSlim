package com.photoslim.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.photoslim.convert.Converter
import com.photoslim.data.AppDatabase
import com.photoslim.data.ConversionRecord
import com.photoslim.data.Settings
import com.photoslim.media.CameraSource
import com.photoslim.util.Permissions
import kotlinx.coroutines.delay

/**
 * The single funnel: finds camera JPEGs added since the watermark that have no finished
 * record, checks each is fully written, and converts them one by one.
 */
class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val settings = Settings(ctx)
        if (!settings.autoConvert) return Result.success()
        val reason = inputData.getString(Scheduler.KEY_REASON) ?: "?"
        if (!Permissions.hasFullImageAccess(ctx)) {
            finish(settings, "Skipped ($reason): no full photo access")
            return Result.success()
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

        if (waitMs != Long.MAX_VALUE) Scheduler.scheduleRetry(ctx, waitMs)
        finish(settings, "Scan ($reason): $converted converted, $failed failed" +
            if (waitMs != Long.MAX_VALUE) ", retry in ${waitMs.coerceAtLeast(5_000) / 1000}s" else "")
        return Result.success()
    }

    private fun retryDelay(p: CameraSource.Photo, rec: ConversionRecord?, now: Long): Long =
        if (rec?.status == ConversionRecord.PENDING && rec.nextAttemptAt > now) rec.nextAttemptAt - now
        else (p.dateAddedSec + ScanPolicy.MIN_AGE_SEC) * 1000 - now

    private fun finish(settings: Settings, summary: String) {
        Log.i(TAG, summary)
        settings.lastScanAt = System.currentTimeMillis()
        settings.lastScanSummary = summary
    }

    /** Used only when WorkManager must run expedited work as a foreground service (API < 31). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Conversion", NotificationManager.IMPORTANCE_MIN),
        )
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("Converting photos to HEIC")
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    private companion object {
        const val TAG = "PhotoSlim"
        const val MAX_ROUNDS = 10
        const val STABILITY_WINDOW_MS = 1_500L
        const val CHANNEL = "conversion"
        const val NOTIFICATION_ID = 1001
    }
}
