package com.dustan.skipread.speak

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * UI-facing reading state, kept in step with [Prefs] by every writer
 * (home circle, dashboard switch, notification-bar switch, settings).
 * Refreshed lazily by the reading UI wiring; never from App.onCreate.
 * A failed read keeps the last known values instead of crashing.
 */
object SpeakState {
    private val _masterEnabled = MutableStateFlow(true)
    val masterEnabled: StateFlow<Boolean> = _masterEnabled

    private val _volumeStop = MutableStateFlow(true)
    val volumeStop: StateFlow<Boolean> = _volumeStop

    private val _shakeStop = MutableStateFlow(true)
    val shakeStop: StateFlow<Boolean> = _shakeStop

    private val _shakeSensitivity = MutableStateFlow(80)
    val shakeSensitivity: StateFlow<Int> = _shakeSensitivity

    private val _selectedCount = MutableStateFlow(0)
    val selectedCount: StateFlow<Int> = _selectedCount


    fun refresh(context: Context) {
        runCatching { _masterEnabled.value = Prefs.masterEnabled(context) }
        runCatching { _volumeStop.value = Prefs.volumeStop(context) }
        runCatching { _shakeStop.value = Prefs.shakeStop(context) }
        runCatching { _shakeSensitivity.value = Prefs.shakeSensitivity(context) }
        runCatching { _selectedCount.value = Prefs.selectedApps(context).size }
    }

    fun onMasterChanged(value: Boolean) {
        _masterEnabled.value = value
    }

    fun onVolumeStopChanged(value: Boolean) {
        _volumeStop.value = value
    }

    fun onShakeStopChanged(value: Boolean) {
        _shakeStop.value = value
    }

    fun onShakeSensitivityChanged(value: Int) {
        _shakeSensitivity.value = value
    }

    fun onSelectedAppsChanged(context: Context) {
        runCatching { _selectedCount.value = Prefs.selectedApps(context).size }
    }

}
