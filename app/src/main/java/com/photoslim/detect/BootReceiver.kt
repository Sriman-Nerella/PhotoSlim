package com.photoslim.detect

import com.photoslim.util.TAG
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.photoslim.data.Settings
import com.photoslim.work.Scheduler

/**
 * After a reboot or an app update: re-check the WorkManager schedule, start Reliable mode
 * if enabled, and scan once for photos taken while PhotoSlim was not running.
 * (WorkManager also restores its own jobs after reboot; this is belt and braces.)
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = Settings(context)
        if (action == Intent.ACTION_BOOT_COMPLETED && !settings.startOnBoot) return
        Log.i(TAG, "BootReceiver: $action")
        Scheduler.ensureScheduled(context)
        WatchService.sync(context, if (action == Intent.ACTION_BOOT_COMPLETED) "boot" else "app-updated")
        Scheduler.requestScan(context, "boot")
    }
}
