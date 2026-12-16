package com.photoslim.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Small key-value settings. Phase 5 builds the real Settings screen on top of this. */
class Settings(context: Context) {


    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("photoslim", Context.MODE_PRIVATE)

    var autoConvert: Boolean
        get() = prefs.getBoolean(KEY_AUTO, false)
        set(v) = prefs.edit().putBoolean(KEY_AUTO, v).apply()

    /** Always-on WatchService (silent notification). Converts immediately even when jobs are held back. */
    var reliableMode: Boolean
        get() = prefs.getBoolean(KEY_RELIABLE, false)
        set(v) = prefs.edit().putBoolean(KEY_RELIABLE, v).apply()

    var startOnBoot: Boolean
        get() = prefs.getBoolean(KEY_BOOT, true)
        set(v) = prefs.edit().putBoolean(KEY_BOOT, v).apply()

    var quality: Int
        get() = prefs.getInt(KEY_QUALITY, 90)
        set(v) = prefs.edit().putInt(KEY_QUALITY, v).apply()

    var preserveGps: Boolean
        get() = prefs.getBoolean(KEY_GPS, true)
        set(v) = prefs.edit().putBoolean(KEY_GPS, v).apply()

    /**
     * Only photos added at or after this time (MediaStore DATE_ADDED, seconds) are converted
     * automatically, so turning the feature on does not bulk-convert the existing library.
     * 0 = not set yet.
     */
    var watermarkSec: Long
        get() = prefs.getLong(KEY_WATERMARK, 0)
        set(v) = prefs.edit().putLong(KEY_WATERMARK, v).apply()

    var lastScanAt: Long
        get() = prefs.getLong(KEY_LAST_SCAN, 0)
        set(v) = prefs.edit().putLong(KEY_LAST_SCAN, v).apply()

    var lastScanSummary: String
        get() = prefs.getString(KEY_LAST_SUMMARY, "") ?: ""
        set(v) = prefs.edit().putString(KEY_LAST_SUMMARY, v).apply()

    /** Convert only while the screen is off, so new HEICs never appear while the phone is in use. */
    var screenOffOnly: Boolean
        get() = prefs.getBoolean(KEY_SCREEN_OFF, true)
        set(v) = prefs.edit().putBoolean(KEY_SCREEN_OFF, v).apply()

    /** Conversions are paused until this time (epoch ms). 0 = not paused, [PAUSED_UNTIL_RESUMED] = no end. */
    var pausedUntil: Long
        get() = prefs.getLong(KEY_PAUSED_UNTIL, 0)
        set(v) = prefs.edit().putLong(KEY_PAUSED_UNTIL, v).apply()

    fun isPaused(nowMs: Long = System.currentTimeMillis()) = pausedUntil > nowMs

    /** Photos found by the last scan but held back (paused or screen on). */
    var waitingCount: Int
        get() = prefs.getInt(KEY_WAITING, 0)
        set(v) = prefs.edit().putInt(KEY_WAITING, v).apply()

    /** Emits whenever any setting changes. */
    fun changes(): Flow<Unit> = callbackFlow {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        prefs.registerOnSharedPreferenceChangeListener(l)
        trySend(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(l) }
    }

    companion object {
        const val PAUSED_UNTIL_RESUMED = Long.MAX_VALUE
        private const val KEY_AUTO = "auto_convert"
        private const val KEY_RELIABLE = "reliable_mode"
        private const val KEY_BOOT = "start_on_boot"
        private const val KEY_QUALITY = "quality"
        private const val KEY_GPS = "preserve_gps"
        private const val KEY_WATERMARK = "watermark_sec"
        private const val KEY_LAST_SCAN = "last_scan_at"
        private const val KEY_LAST_SUMMARY = "last_scan_summary"
        private const val KEY_SCREEN_OFF = "screen_off_only"
        private const val KEY_PAUSED_UNTIL = "paused_until"
        private const val KEY_WAITING = "waiting_count"
    }
}
