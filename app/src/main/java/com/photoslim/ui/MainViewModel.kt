package com.photoslim.ui

import android.app.Application
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.photoslim.check.AcceptanceCheck
import com.photoslim.convert.Converter
import com.photoslim.convert.HeicCapability
import com.photoslim.data.AppDatabase
import com.photoslim.data.ConversionRecord
import com.photoslim.data.Settings
import com.photoslim.data.StatusCount
import com.photoslim.detect.WatchService
import com.photoslim.device.BatteryGuidance
import com.photoslim.media.CameraSource
import com.photoslim.util.Permissions
import com.photoslim.work.ConversionRunner
import com.photoslim.work.PauseControl
import com.photoslim.work.Scanner
import com.photoslim.work.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Calendar

/** State for the Dashboard, History and Settings screens. */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    enum class HistoryFilter(val label: String, val statuses: List<String>) {
        ALL("All", emptyList()),
        DONE("Converted", listOf(ConversionRecord.DONE)),
        FAILED("Failed", listOf(ConversionRecord.FAILED)),
        PENDING("Pending", listOf(ConversionRecord.PENDING, ConversionRecord.IN_PROGRESS)),
    }

    data class State(
        val capability: HeicCapability.Info? = null,
        // Settings
        val autoConvert: Boolean = false,
        val reliableMode: Boolean = false,
        val startOnBoot: Boolean = true,
        val quality: Int = 90,
        val preserveGps: Boolean = true,
        val screenOffOnly: Boolean = true,
        val pausedUntil: Long = 0,
        val waitingCount: Int = 0,
        val watermarkSec: Long = 0,
        val lastScan: String = "",
        val lastScanAt: Long = 0,
        // Device state, refreshed on resume
        val fullAccess: Boolean = false,
        val mediaLocation: Boolean = false,
        val notifications: Boolean = true,
        val batteryExempt: Boolean = false,
        val serviceRunning: Boolean = false,
        val vendorShortcuts: List<BatteryGuidance.Shortcut> = emptyList(),
        // Database
        val counts: List<StatusCount> = emptyList(),
        val today: Int = 0,
        val lastDone: ConversionRecord? = null,
        val history: List<ConversionRecord> = emptyList(),
        val historyFilter: HistoryFilter = HistoryFilter.ALL,
        val historyLimit: Int = PAGE,
        // Manual conversion tool
        val photos: List<CameraSource.Photo> = emptyList(),
        val busy: Set<Long> = emptySet(),
        val results: List<Converter.Outcome> = emptyList(),
        val acceptance: AcceptanceCheck.Report? = null,
        val checking: Boolean = false,
    ) {
        private fun count(status: String) = counts.firstOrNull { it.status == status }
        val converted get() = count(ConversionRecord.DONE)?.count ?: 0
        val failed get() = count(ConversionRecord.FAILED)?.count ?: 0
        val pending get() = (count(ConversionRecord.PENDING)?.count ?: 0) + (count(ConversionRecord.IN_PROGRESS)?.count ?: 0)
        val originalBytes get() = count(ConversionRecord.DONE)?.sourceBytes ?: 0
        val heicBytes get() = count(ConversionRecord.DONE)?.outputBytes ?: 0
        val savedBytes get() = (originalBytes - heicBytes).coerceAtLeast(0)
    }

    private val settings = Settings(app)
    private val dao = AppDatabase.get(app).conversions()
    private val runner = ConversionRunner(app)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val historyQuery = MutableStateFlow(HistoryFilter.ALL to PAGE)

    init {
        viewModelScope.launch(Dispatchers.Default) {
            val cap = HeicCapability.detect()
            _state.update { it.copy(capability = cap) }
        }
        viewModelScope.launch {
            settings.changes().collect {
                _state.update {
                    it.copy(
                        autoConvert = settings.autoConvert,
                        reliableMode = settings.reliableMode,
                        startOnBoot = settings.startOnBoot,
                        watermarkSec = settings.watermarkSec,
                        lastScan = settings.lastScanSummary,
                        lastScanAt = settings.lastScanAt,
                        quality = settings.quality,
                        preserveGps = settings.preserveGps,
                        screenOffOnly = settings.screenOffOnly,
                        pausedUntil = settings.pausedUntil,
                        waitingCount = settings.waitingCount,
                    )
                }
                // The service starts/stops asynchronously after a settings change.
                delay(800)
                _state.update { it.copy(serviceRunning = WatchService.running) }
            }
        }
        viewModelScope.launch { dao.counts().collect { c -> _state.update { it.copy(counts = c) } } }
        viewModelScope.launch { dao.doneSinceFlow(startOfToday()).collect { n -> _state.update { it.copy(today = n) } } }
        viewModelScope.launch { dao.lastDone().collect { r -> _state.update { it.copy(lastDone = r) } } }
        viewModelScope.launch { observeHistory() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun observeHistory() {
        historyQuery
            .flatMapLatest { (f, limit) -> dao.history(f.statuses.isEmpty(), f.statuses.ifEmpty { listOf("") }, limit) }
            .collect { rows -> _state.update { it.copy(history = rows) } }
    }

    /** Screen visible again: refresh device state, and use the visit as a detection source. */
    fun onResume() {
        val app = getApplication<Application>()
        _state.update {
            it.copy(
                fullAccess = Permissions.hasFullImageAccess(app),
                mediaLocation = Permissions.hasMediaLocation(app),
                notifications = Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(app, android.Manifest.permission.POST_NOTIFICATIONS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED,
                batteryExempt = BatteryGuidance.isIgnoringBatteryOptimizations(app),
                vendorShortcuts = BatteryGuidance.vendorShortcuts(app),
                serviceRunning = WatchService.running,
            )
        }
        Scheduler.requestScan(app, "app-start")
        WatchService.sync(app, "app-start")
    }

    fun setAutoConvert(enabled: Boolean) {
        val app = getApplication<Application>()
        if (enabled && settings.watermarkSec == 0L) settings.watermarkSec = System.currentTimeMillis() / 1000
        settings.autoConvert = enabled
        Scheduler.ensureScheduled(app)
        Scheduler.requestScan(app, "enabled")
        WatchService.sync(app, "enabled")
    }

    fun setReliableMode(enabled: Boolean) {
        settings.reliableMode = enabled
        WatchService.sync(getApplication(), "reliable-mode")
    }

    fun setStartOnBoot(enabled: Boolean) { settings.startOnBoot = enabled }
    fun setQuality(q: Int) { settings.quality = q }
    fun setPreserveGps(v: Boolean) { settings.preserveGps = v }
    fun scanNow() = Scheduler.requestScan(getApplication(), Scanner.MANUAL_REASON)

    fun setScreenOffOnly(v: Boolean) {
        settings.screenOffOnly = v
        Scheduler.requestScan(getApplication(), "setting")
        WatchService.sync(getApplication(), "setting")
    }

    /** @param durationMs null = until resumed */
    fun pause(durationMs: Long?) = PauseControl.pause(getApplication(), durationMs)
    fun resume() = PauseControl.resume(getApplication())

    fun setHistoryFilter(f: HistoryFilter) {
        _state.update { it.copy(historyFilter = f, historyLimit = PAGE) }
        historyQuery.value = f to PAGE
    }

    fun showMoreHistory() {
        _state.update { it.copy(historyLimit = it.historyLimit + PAGE) }
        historyQuery.value = _state.value.historyFilter to _state.value.historyLimit
    }

    fun retry(record: ConversionRecord) {
        viewModelScope.launch {
            if (dao.retry(record.sourceId, System.currentTimeMillis()) > 0) {
                Scheduler.requestScan(getApplication(), "retry")
            }
        }
    }

    fun loadCameraPhotos() {
        viewModelScope.launch(Dispatchers.IO) {
            val photos = runCatching { CameraSource.latest(getApplication<Application>().contentResolver, 30) }
                .getOrDefault(emptyList())
            _state.update { it.copy(photos = photos) }
        }
    }

    /** Manual conversion from the Tools screen: converts again even if already done. */
    fun convert(photo: CameraSource.Photo) {
        if (photo.id in _state.value.busy) return
        _state.update { it.copy(busy = it.busy + photo.id) }
        val options = Converter.Options(quality = settings.quality, preserveGps = settings.preserveGps)
        viewModelScope.launch {
            val outcome = runner.run(photo, options, ConversionRunner.Mode.MANUAL)
            _state.update { it.copy(busy = it.busy - photo.id, results = listOfNotNull(outcome) + it.results) }
        }
    }

    fun runAcceptanceCheck() {
        if (_state.value.checking) return
        _state.update { it.copy(checking = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val report = AcceptanceCheck(getApplication()).run()
            _state.update { it.copy(checking = false, acceptance = report) }
        }
    }

    private fun startOfToday() = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private companion object {
        const val PAGE = 100
    }
}
