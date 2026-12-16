package com.photoslim.detect

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.photoslim.work.PauseControl

/** Pause / Resume buttons in the Reliable-mode notification. */
class PauseReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_PAUSE_3H -> PauseControl.pause(context, 3 * 60 * 60 * 1000L)
            ACTION_RESUME -> PauseControl.resume(context)
        }
    }

    companion object {
        const val ACTION_PAUSE_3H = "com.photoslim.action.PAUSE_3H"
        const val ACTION_RESUME = "com.photoslim.action.RESUME"

        fun intent(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
            context, action.hashCode(),
            Intent(context, PauseReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
