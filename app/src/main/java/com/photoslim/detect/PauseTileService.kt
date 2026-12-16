package com.photoslim.detect

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.photoslim.R
import com.photoslim.data.Settings
import com.photoslim.ui.MainActivity
import com.photoslim.work.PauseControl

/**
 * Quick Settings tile. On = converting; tap to pause until tapped again.
 * If auto-convert is off, tapping opens the app instead.
 */
class PauseTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        update()
    }

    override fun onClick() {
        super.onClick()
        val settings = Settings(this)
        when {
            !settings.autoConvert -> openApp()
            settings.isPaused() -> PauseControl.resume(this)
            else -> PauseControl.pause(this, null)
        }
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        val settings = Settings(this)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_photoslim)
        tile.label = "PhotoSlim"
        val (state, subtitle) = when {
            !settings.autoConvert -> Tile.STATE_INACTIVE to "Off"
            settings.isPaused() -> Tile.STATE_INACTIVE to "Paused"
            else -> Tile.STATE_ACTIVE to "Converting"
        }
        tile.state = state
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = subtitle
        tile.updateTile()
    }

    @Suppress("DEPRECATION")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityAndCollapse(intent)
        }
    }
}
