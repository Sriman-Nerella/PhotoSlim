package com.photoslim.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** App settings and small bits of scan state, in SharedPreferences "photoslim". */
class Settings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("photoslim", Context.MODE_PRIVATE)

    var autoConvert by pref("auto_convert", false)

    /** Always-on WatchService (silent notification). Converts immediately even when jobs are held back. */
    var reliableMode by pref("reliable_mode", false)

    var startOnBoot by pref("start_on_boot", true)

    var quality by pref("quality", 90)

    var preserveGps by pref("preserve_gps", true)

    /** Convert only while the screen is off, so new HEICs never appear while the phone is in use. */
    var screenOffOnly by pref("screen_off_only", true)

    /** Conversions are paused until this time (epoch ms). 0 = not paused, [PAUSED_UNTIL_RESUMED] = no end. */
    var pausedUntil by pref("paused_until", 0L)

    fun isPaused(nowMs: Long = System.currentTimeMillis()) = pausedUntil > nowMs

    /**
     * Only photos added at or after this time (MediaStore DATE_ADDED, seconds) are converted
     * automatically, so turning the feature on does not bulk-convert the existing library.
     * 0 = not set yet.
     */
    var watermarkSec by pref("watermark_sec", 0L)

    /** Scans start here (seconds): earlier photos are finished and past the redo window. See Scanner. */
    var scanFromSec by pref("scan_from_sec", 0L)

    /** Photos found by the last scan but held back (paused or screen on). */
    var waitingCount by pref("waiting_count", 0)

    var lastScanAt by pref("last_scan_at", 0L)

    var lastScanSummary by pref("last_scan_summary", "")

    /** Emits whenever any setting changes. */
    fun changes(): Flow<Unit> = callbackFlow {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        prefs.registerOnSharedPreferenceChangeListener(l)
        trySend(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(l) }
    }

    /** A property stored under [key]; its type comes from [default]. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(key: String, default: T) = object : ReadWriteProperty<Any, T> {
        override fun getValue(thisRef: Any, property: KProperty<*>): T = when (default) {
            is Boolean -> prefs.getBoolean(key, default)
            is Int -> prefs.getInt(key, default)
            is Long -> prefs.getLong(key, default)
            is String -> prefs.getString(key, default) ?: default
            else -> error("Unsupported setting type for $key")
        } as T

        override fun setValue(thisRef: Any, property: KProperty<*>, value: T) {
            val editor = prefs.edit()
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
                else -> error("Unsupported setting type for $key")
            }
            editor.apply()
        }
    }

    companion object {
        const val PAUSED_UNTIL_RESUMED = Long.MAX_VALUE
    }
}
