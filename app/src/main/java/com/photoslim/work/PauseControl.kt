package com.photoslim.work

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.photoslim.data.Settings
import com.photoslim.detect.PauseTileService
import com.photoslim.detect.WatchService
import java.util.concurrent.TimeUnit

/**
 * Pausing stops conversions without turning auto-convert off: photos taken meanwhile are
 * still found, and converted once the pause ends (timed pauses end by themselves).
 */
object PauseControl {

    private const val WORK_RESUME = "resume"
    const val RESUME_REASON = "resume"

    /** @param durationMs null = until resumed */
    fun pause(context: Context, durationMs: Long?) {
        val settings = Settings(context)
        val until = if (durationMs == null) Settings.PAUSED_UNTIL_RESUMED else System.currentTimeMillis() + durationMs
        settings.pausedUntil = until
        val wm = WorkManager.getInstance(context)
        if (durationMs == null) {
            wm.cancelUniqueWork(WORK_RESUME)
        } else {
            val request = OneTimeWorkRequestBuilder<KickWorker>()
                .setInitialDelay(durationMs, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(Scheduler.KEY_REASON to RESUME_REASON))
                .build()
            wm.enqueueUniqueWork(WORK_RESUME, ExistingWorkPolicy.REPLACE, request)
        }
        refresh(context, "pause")
    }

    fun resume(context: Context) {
        Settings(context).pausedUntil = 0
        WorkManager.getInstance(context).cancelUniqueWork(WORK_RESUME)
        refresh(context, RESUME_REASON)
        Scheduler.requestScan(context, RESUME_REASON)
    }

    /** Timed pause ran out: clear it and update what the user sees. */
    fun onResumeTime(context: Context) {
        val settings = Settings(context)
        if (settings.pausedUntil != 0L && !settings.isPaused()) settings.pausedUntil = 0
        refresh(context, RESUME_REASON)
    }

    /** Updates the Reliable-mode notification and the Quick Settings tile. */
    fun refresh(context: Context, reason: String) {
        WatchService.sync(context, reason)
        runCatching { TileService.requestListeningState(context, ComponentName(context, PauseTileService::class.java)) }
    }
}
