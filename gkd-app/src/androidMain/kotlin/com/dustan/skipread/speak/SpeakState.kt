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
    private val _masterEnabled = MutableStateFlow(false)
    val masterEnabled: StateFlow<Boolean> = _masterEnabled

    private val _volumeStop = MutableStateFlow(true)
    val volumeStop: StateFlow<Boolean> = _volumeStop

    private val _shakeStop = MutableStateFlow(false)
    val shakeStop: StateFlow<Boolean> = _shakeStop

    private val _shakeSensitivity = MutableStateFlow(80)
    val shakeSensitivity: StateFlow<Int> = _shakeSensitivity

    private val _selectedCount = MutableStateFlow(0)
    val selectedCount: StateFlow<Int> = _selectedCount


    // Installed-only count cache: refresh runs from composition, so
    // package-manager lookups for the same ticked set are reused
    // briefly instead of on every recomposition.
    private var cachedSelected: Set<String>? = null
    private var cachedInstalledCount = 0
    private var cachedAtMillis = 0L

    /** Ticked apps that are still installed; uninstalled ghosts do not count. */
    @Synchronized
    private fun installedSelectedCount(context: Context): Int {
        val selected = Prefs.selectedApps(context)
        val now = System.currentTimeMillis()
        if (selected == cachedSelected && now - cachedAtMillis < 60_000L) {
            return cachedInstalledCount
        }
        val pm = context.packageManager
        // Ghost ticks (uninstalled apps) are removed from storage,
        // not just hidden from the count.
        runCatching {
            Prefs.pruneGhostSelectedApps(context) { pkg ->
                runCatching { pm.getApplicationInfo(pkg, 0) }.isSuccess
            }
        }
        val kept = Prefs.selectedApps(context)
        val count = kept.count { pkg ->
            runCatching { pm.getApplicationInfo(pkg, 0) }.isSuccess
        }
        cachedSelected = kept
        cachedInstalledCount = count
        cachedAtMillis = now
        return count
    }

    fun refresh(context: Context) {
        runCatching { _masterEnabled.value = Prefs.masterEnabled(context) }
        runCatching { _volumeStop.value = Prefs.volumeStop(context) }
        runCatching { _shakeStop.value = Prefs.shakeStop(context) }
        runCatching { _shakeSensitivity.value = Prefs.shakeSensitivity(context) }
        runCatching { _selectedCount.value = installedSelectedCount(context) }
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
        runCatching { _selectedCount.value = installedSelectedCount(context) }
    }

}
