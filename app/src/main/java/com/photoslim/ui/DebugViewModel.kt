package com.photoslim.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.photoslim.convert.Converter
import com.photoslim.convert.HeicCapability
import com.photoslim.media.CameraSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Phase 2 prototype: convert chosen camera photos by hand and show the measurements. */
class DebugViewModel(app: Application) : AndroidViewModel(app) {

    data class State(
        val capability: HeicCapability.Info? = null,
        val photos: List<CameraSource.Photo> = emptyList(),
        val quality: Int = 90,
        val preserveGps: Boolean = true,
        val busy: Set<Long> = emptySet(),
        val results: List<Converter.Outcome> = emptyList(),
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val converter = Converter(app)
    // One conversion at a time: a 50 MP bitmap is ~200 MB.
    private val lock = Mutex()

    init {
        viewModelScope.launch(Dispatchers.Default) {
            val cap = HeicCapability.detect()
            _state.update { it.copy(capability = cap) }
        }
    }

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { CameraSource.latest(getApplication<Application>().contentResolver, 30) }
            _state.update {
                it.copy(photos = result.getOrDefault(emptyList()), error = result.exceptionOrNull()?.message)
            }
        }
    }

    fun setQuality(q: Int) = _state.update { it.copy(quality = q) }
    fun setPreserveGps(v: Boolean) = _state.update { it.copy(preserveGps = v) }

    fun convert(photo: CameraSource.Photo) {
        if (photo.id in _state.value.busy) return
        _state.update { it.copy(busy = it.busy + photo.id) }
        val options = Converter.Options(quality = _state.value.quality, preserveGps = _state.value.preserveGps)
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { lock.withLock { converter.convert(photo, options) } }
            _state.update { it.copy(busy = it.busy - photo.id, results = listOf(outcome) + it.results) }
        }
    }
}
