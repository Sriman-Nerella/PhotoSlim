package com.photoslim

import android.app.Application
import com.photoslim.work.Scheduler

class PhotoSlimApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Cheap and idempotent (KEEP policies): makes sure the trigger and periodic
        // reconcile exist after updates, data clears, or force-stops.
        Scheduler.ensureScheduled(this)
        // Reliable mode is started from the activity, boot, or package update; starting an FGS
        // here would fail whenever the process is woken in the background by a job.
    }
}
