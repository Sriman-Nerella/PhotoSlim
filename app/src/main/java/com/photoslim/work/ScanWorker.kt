package com.photoslim.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters

/** WorkManager entry point for a scan. The scan logic lives in [Scanner]. */
class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val reason = inputData.getString(Scheduler.KEY_REASON) ?: "?"
        val result = Scanner.scan(applicationContext, reason)
        result.retryInMs?.let { Scheduler.scheduleRetry(applicationContext, it) }
        return Result.success()
    }

    /** Used only when WorkManager must run expedited work as a foreground service (API < 31). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Conversion", NotificationManager.IMPORTANCE_MIN))
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(com.photoslim.R.drawable.ic_stat_photoslim)
            .setContentTitle("Converting photos to HEIC")
            .setOngoing(true)
            .setSilent(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private companion object {
        const val CHANNEL = "conversion"
        const val NOTIFICATION_ID = 1001
    }
}
