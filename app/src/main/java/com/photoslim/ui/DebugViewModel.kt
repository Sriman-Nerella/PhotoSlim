package com.photoslim.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.photoslim.convert.Converter
import com.photoslim.convert.HeicCapability
import com.photoslim.data.AppDatabase
import com.photoslim.data.ConversionRecord
import com.photoslim.data.Settings
import com.photoslim.data.StatusCount
import com.photoslim.media.CameraSource
import com.photoslim.util.Permissions
import com.photoslim.detect.WatchService
import com.photoslim.device.BatteryGuidance
import com.photoslim.work.ConversionRunner
import com.photoslim.work.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Prototype screen state: auto-convert status, history, and manual conversions. */
class DebugViewModel(app: Application) : AndroidViewModel(app) {

    data class State(
        val capability: HeicCapability.Info? = null,
        val autoConvert: Boolean = false,
        val reliableMode: Boolean = false,
        val startOnBoot: Boolean = true,
        val batteryExempt: Boolean = false,
        val vendorShortcuts: List<BatteryGuidance.Shortcut> = emptyList(),
        val fullAccess: Boolean = false,
        val watermarkSec: Long = 0,
        val lastScan: String = "",
        val lastScanAt: Long = 0,
        val quality: Int = 90,
        val preserveGps: Boolean = true,
        val counts: List<StatusCount> = emptyList(),
        val recent: List<ConversionRecord> = emptyList(),
        val photos: List<CameraSource.Photo> = emptyList(),
        val busy: Set<Long> = emptySet(),
        val results: List<Converter.Outcome> = emptyList(),
        val error: String? = null,
    )

    private val settings = Settings(app)
    private val dao = AppDatabase.get(app).conversions()
    private val runner = ConversionRunner(app)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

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
                    )
                }
            }
        }
        viewModelScope.launch { dao.counts().collect { c -> _state.update { it.copy(counts = c) } } }
        viewModelScope.launch { dao.recent(20).collect { r -> _state.update { it.copy(recent = r) } } }
    }

    /** Called when the screen becomes visible: refresh, and use the visit as a detection source. */
    fun onResume() {
        val app = getApplication<Application>()
        _state.update {
            it.copy(
                fullAccess = Permissions.hasFullImageAccess(app),
                batteryExempt = BatteryGuidance.isIgnoringBatteryOptimizations(app),
                vendorShortcuts = BatteryGuidance.vendorShortcuts(app),
            )
        }
        Scheduler.requestScan(app, "app-start")
        WatchService.sync(app, "app-start")
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { CameraSource.latest(app.contentResolver, 30) }
            _state.update {
                it.copy(photos = result.getOrDefault(emptyList()), error = result.exceptionOrNull()?.message)
            }
        }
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

    fun scanNow() = Scheduler.requestScan(getApplication(), "manual")

    fun setQuality(q: Int) { settings.quality = q }
    fun setPreserveGps(v: Boolean) { settings.preserveGps = v }

    fun convert(photo: CameraSource.Photo) {
        if (photo.id in _state.value.busy) return
        _state.update { it.copy(busy = it.busy + photo.id) }
        val options = Converter.Options(quality = settings.quality, preserveGps = settings.preserveGps)
        viewModelScope.launch {
            val outcome = runner.run(photo, options, ConversionRunner.Mode.MANUAL)
            _state.update {
                it.copy(busy = it.busy - photo.id, results = listOfNotNull(outcome) + it.results)
            }
        }
    }
}
