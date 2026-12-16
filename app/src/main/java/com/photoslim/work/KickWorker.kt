package com.photoslim.work

import com.photoslim.util.TAG
import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters

/** Tiny worker that turns a trigger (content change, periodic tick, retry) into a scan request. */
class KickWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val reason = inputData.getString(Scheduler.KEY_REASON) ?: "kick"
        // Watchdog: if Reliable mode is on but its service was killed, bring it back.
        // (Allowed from the background once the app is exempt from battery optimization.)
        if (reason == "periodic") com.photoslim.detect.WatchService.sync(applicationContext, "watchdog")
        if (reason == PauseControl.RESUME_REASON) PauseControl.onResumeTime(applicationContext)
        val ownOutputOnly = reason == "content-trigger" &&
            Scanner.onlyOwnOutput(applicationContext, triggeredContentUris)
        if (ownOutputOnly) {
            Log.d(TAG, "content trigger: only our own HEICs changed, no scan")
        } else {
            Scheduler.requestScan(applicationContext, reason)
        }
        // The content trigger is one-shot: queue the next one behind this run.
        if (inputData.getBoolean(Scheduler.KEY_REARM, false)) {
            Scheduler.armContentTrigger(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}
