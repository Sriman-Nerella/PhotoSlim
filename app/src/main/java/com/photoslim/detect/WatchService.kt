package com.photoslim.detect

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.text.format.DateFormat
import androidx.core.content.ContextCompat
import java.util.Date
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.photoslim.data.AppDatabase
import com.photoslim.data.Settings
import com.photoslim.ui.MainActivity
import com.photoslim.work.Scanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Reliable mode: a long-running foreground service that watches MediaStore with a
 * ContentObserver and converts new photos itself. Unlike WorkManager jobs, it is not held
 * back by JobScheduler restrictions (e.g. Vivo's thermal policy), so HEICs appear within
 * seconds. FGS type specialUse has no daily time limit and may start at boot.
 */
class WatchService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pending: Job? = null
    private val changedUris = LinkedHashSet<Uri>()

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uris: Collection<Uri>, flags: Int) {
            synchronized(changedUris) { changedUris += uris }
            scheduleScan("observer", DEBOUNCE_MS, checkOwnOutput = true)
        }

        /** API 29 only delivers single-URI callbacks. */
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (uri != null) synchronized(changedUris) { changedUris += uri }
            scheduleScan("observer", DEBOUNCE_MS, checkOwnOutput = uri != null)
        }
    }

    /** Screen turned off: photos held back while the phone was in use can be converted now. */
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (Settings(context).screenOffOnly) scheduleScan("screen-off", 1_000, checkOwnOutput = false)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        contentResolver.registerContentObserver(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true, observer,
        )
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        running = true
        Log.i(TAG, "WatchService started")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val settings = Settings(this)
        if (!settings.reliableMode || !settings.autoConvert) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Catch anything captured while the service was not running.
        scheduleScan(intent?.getStringExtra(EXTRA_REASON) ?: "service-start", 0, checkOwnOutput = false)
        return START_STICKY
    }

    /**
     * Debounces bursts of MediaStore changes. Only the waiting period is cancellable:
     * once a scan starts it runs in its own job and is never interrupted by new events.
     */
    private fun scheduleScan(reason: String, delayMs: Long, checkOwnOutput: Boolean) {
        synchronized(this) {
            pending?.cancel()
            pending = scope.launch {
                delay(delayMs)
                val uris = synchronized(changedUris) { changedUris.toList().also { changedUris.clear() } }
                scope.launch {
                    if (checkOwnOutput && Scanner.onlyOwnOutput(this@WatchService, uris)) return@launch
                    val result = Scanner.scan(this@WatchService, reason)
                    updateNotification()
                    result.retryInMs?.let { scheduleScan("retry", it, checkOwnOutput = false) }
                }
            }
        }
    }

    private suspend fun updateNotification() {
        val startOfDay = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val today = AppDatabase.get(this).conversions().doneSince(startOfDay)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(today))
    }

    private fun buildNotification(today: Int?): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Reliable mode", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while PhotoSlim watches for new photos"
                setShowBadge(false)
            },
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val settings = Settings(this)
        val paused = settings.isPaused()
        val waiting = settings.waitingCount
        val title = when {
            paused && settings.pausedUntil == Settings.PAUSED_UNTIL_RESUMED -> "Paused"
            paused -> "Paused until ${DateFormat.getTimeFormat(this).format(Date(settings.pausedUntil))}"
            else -> "Watching for new photos"
        }
        val text = when {
            waiting > 0 && paused -> "$waiting photo(s) will convert when you resume"
            waiting > 0 && settings.screenOffOnly -> "$waiting photo(s) will convert when the screen is off"
            today != null -> "$today converted to HEIC today"
            else -> "New camera photos are converted to HEIC"
        }
        val action = if (paused) {
            NotificationCompat.Action(0, "Resume", PauseReceiver.intent(this, PauseReceiver.ACTION_RESUME))
        } else {
            NotificationCompat.Action(0, "Pause 3 h", PauseReceiver.intent(this, PauseReceiver.ACTION_PAUSE_3H))
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(com.photoslim.R.drawable.ic_stat_photoslim)
            .setContentTitle(title)
            .setContentText(text)
            .addAction(action)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(observer)
        runCatching { unregisterReceiver(screenOff) }
        scope.cancel()
        running = false
        Log.i(TAG, "WatchService stopped")
        super.onDestroy()
    }

    companion object {
        /** True while the service is alive in this process (shown on the dashboard). */
        @Volatile var running = false
            private set

        private const val TAG = "PhotoSlim"
        private const val CHANNEL = "reliable_mode"
        private const val NOTIFICATION_ID = 1002
        private const val DEBOUNCE_MS = 2_000L
        private const val EXTRA_REASON = "reason"

        /** Starts or stops the service to match settings. Safe to call repeatedly. */
        fun sync(context: Context, reason: String) {
            val settings = Settings(context)
            val intent = Intent(context, WatchService::class.java).putExtra(EXTRA_REASON, reason)
            if (settings.reliableMode && settings.autoConvert) {
                try {
                    context.startForegroundService(intent)
                } catch (e: Exception) {
                    // Background start not allowed right now (e.g. ForegroundServiceStartNotAllowedException).
                    // WorkManager detection keeps working; the service starts on the next app open or boot.
                    Log.w(TAG, "Could not start WatchService ($reason): $e")
                }
            } else {
                context.stopService(intent)
            }
        }
    }
}
