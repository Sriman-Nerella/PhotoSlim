package com.photoslim.work

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Tiny worker that turns a trigger (content change, periodic tick, retry) into a scan request. */
class KickWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val reason = inputData.getString(Scheduler.KEY_REASON) ?: "kick"
        if (reason == "content-trigger") {
            val uris = triggeredContentUris.size
            android.util.Log.d("PhotoSlim", "content trigger fired ($uris uris)")
        }
        Scheduler.requestScan(applicationContext, reason)
        // The content trigger is one-shot: queue the next one behind this run.
        if (inputData.getBoolean(Scheduler.KEY_REARM, false)) {
            Scheduler.armContentTrigger(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}
