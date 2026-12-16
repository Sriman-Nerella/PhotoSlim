package com.photoslim.work

import android.content.Context
import android.provider.MediaStore
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.photoslim.data.Settings
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Every detection source ends in [requestScan], which appends to one unique work chain.
 * Scans are idempotent, so a duplicate request costs one cheap query, never a duplicate HEIC.
 *
 * Detection sources:
 *  - content-URI trigger on MediaStore images (JobScheduler holds it, so it survives
 *    process death; WorkManager re-registers it after reboot)
 *  - 15-minute periodic reconcile (safety net if a trigger is missed or delayed)
 *  - app start, and delayed retries for photos still being written
 */
object Scheduler {

    private const val TAG = "PhotoSlim"
    const val WORK_SCAN = "scan"
    const val WORK_TRIGGER = "camera-trigger"
    const val WORK_RECONCILE = "reconcile"
    const val WORK_RETRY = "scan-retry"
    const val KEY_REASON = "reason"
    const val KEY_REARM = "rearm"

    fun requestScan(context: Context, reason: String) {
        if (!Settings(context).autoConvert) return
        Log.d(TAG, "scan requested: $reason")
        val request = OneTimeWorkRequestBuilder<ScanWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(workDataOf(KEY_REASON to reason))
            .addTag(WORK_SCAN)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_SCAN, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Arms (or re-arms) the one-shot content trigger on the MediaStore images collection. */
    fun armContentTrigger(context: Context, policy: ExistingWorkPolicy) {
        val constraints = Constraints.Builder()
            .addContentUriTrigger(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true)
            .setTriggerContentUpdateDelay(Duration.ofSeconds(2))
            .setTriggerContentMaxDelay(Duration.ofSeconds(10))
            .build()
        val request = OneTimeWorkRequestBuilder<KickWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(KEY_REASON to "content-trigger", KEY_REARM to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_TRIGGER, policy, request)
    }

    fun scheduleRetry(context: Context, delayMs: Long) {
        val request = OneTimeWorkRequestBuilder<KickWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(5_000), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(KEY_REASON to "retry"))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_RETRY, ExistingWorkPolicy.REPLACE, request)
    }

    /** Idempotent: call on every app start and whenever auto-convert is toggled. */
    fun ensureScheduled(context: Context) {
        val wm = WorkManager.getInstance(context)
        if (!Settings(context).autoConvert) {
            listOf(WORK_TRIGGER, WORK_RECONCILE, WORK_RETRY, WORK_SCAN).forEach(wm::cancelUniqueWork)
            return
        }
        armContentTrigger(context, ExistingWorkPolicy.KEEP)
        val reconcile = PeriodicWorkRequestBuilder<KickWorker>(15, TimeUnit.MINUTES)
            .setInputData(workDataOf(KEY_REASON to "periodic"))
            .build()
        wm.enqueueUniquePeriodicWork(WORK_RECONCILE, ExistingPeriodicWorkPolicy.KEEP, reconcile)
    }
}
