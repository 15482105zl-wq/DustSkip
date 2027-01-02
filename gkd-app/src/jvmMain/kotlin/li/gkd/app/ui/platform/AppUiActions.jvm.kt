package li.gkd.app.ui.platform

import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.DesktopRuntime
import li.gkd.app.SimulatedService
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.selectedSimulatedAutomator
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.util.ToastUtils

@Composable
actual fun privilegeAvailable() =
    DesktopRuntime.requireCurrent()
        .simulator
        .settings
        .collectAsStateWithLifecycle()
        .value
        .privilege
        .available

@Composable
actual fun ignoresBatteryOptimizations(): Boolean? =
    DesktopRuntime.requireCurrent()
        .simulator
        .settings
        .collectAsStateWithLifecycle()
        .value
        .environment()
        .android
        .ignoreBatteryOptimizations

// Notification reading is Android only; there is no Desktop equivalent.
@Composable actual fun notificationListenerEnabled(): Boolean = false

actual fun observeSpeakRunning(): StateFlow<Boolean> = MutableStateFlow(false)

actual fun observeSpeakMasterEnabled(): StateFlow<Boolean> = MutableStateFlow(true)

actual fun toggleSpeakMaster(): PlatformResult<Boolean> = PlatformResult.Unsupported

actual fun observeSpeakSpeaking(): StateFlow<Boolean> = MutableStateFlow(false)

actual fun stopSpeakCurrent() {}

actual fun stopSpeakAll() {}

actual fun observeSpeakVolumeStop(): StateFlow<Boolean> = MutableStateFlow(true)

actual fun setSpeakVolumeStop(enabled: Boolean) {}

actual fun observeSpeakShakeStop(): StateFlow<Boolean> = MutableStateFlow(true)

actual fun setSpeakShakeStop(enabled: Boolean) {}

actual fun observeShakeSensitivity(): StateFlow<Int> = MutableStateFlow(80)

actual fun setShakeSensitivity(sensitivity: Int) {}

actual fun observeSpeakSelectedCount(): StateFlow<Int> = MutableStateFlow(0)

actual fun speakLegacyImportFailed(): Boolean = false


@Composable actual fun RefreshPermissions() {}

actual fun openAppDetails() {
    ToastUtils.show(Res.string.platform_action_unsupported.getSync())
}

actual fun UiHost.launchApp(appId: String): PlatformResult<Boolean> = PlatformResult.Unsupported

actual suspend fun openRecents() {
    ToastUtils.show(Res.string.platform_action_unsupported.getSync())
}

actual fun openA11ySettings() {
    DesktopRuntime.requireCurrent().services.setEnabled(SimulatedService.Accessibility, true)
}

actual fun switchAutomator() {
    val runtime = DesktopRuntime.requireCurrent()
    val services = runtime.simulator.settings.value.services
    val enabled = !(services.serviceEnabled || services.automationRunning)
    SettingsRepository.updateSettings { it.copy(enableAutomator = enabled) }
    if (enabled) {
        runtime.services.setEnabled(selectedSimulatedAutomator(), true)
    } else {
        runtime.services.setEnabled(SimulatedService.Accessibility, false)
        runtime.services.setEnabled(SimulatedService.Automation, false)
    }
}

actual fun dynamicColorAvailable() = true

actual fun requestSpeakRebind() {}

actual fun setPrivilegedA11yEnabled(enabled: Boolean) {
    SettingsRepository.updateSettings { it.copy(enablePrivilegedA11y = enabled) }
}
actual fun requestSpeakRebindManual() {}


actual fun islandSupported(): Boolean = false
actual fun observeIslandEnabled(): StateFlow<Boolean> = MutableStateFlow(false)
actual fun setIslandEnabled(enabled: Boolean) {}
@Composable actual fun islandOverlayGranted(): Boolean = false
actual fun openIslandOverlaySettings() {}
actual fun observeIslandOffset(): StateFlow<Pair<Int, Int>> = MutableStateFlow(0 to 0)
actual fun setIslandOffset(xDp: Int, yDp: Int) {}
actual fun islandPreview(title: String, body: String): Boolean = false
actual fun islandPreviewWithReason(
    title: String,
    body: String,
): com.dustan.skipread.island.IslandLogic.PreviewResult =
    com.dustan.skipread.island.IslandLogic.PreviewResult.NO_PERMISSION
actual fun observeIslandWindowStatus():
    StateFlow<com.dustan.skipread.island.IslandLogic.WindowStatus> =
    MutableStateFlow(com.dustan.skipread.island.IslandLogic.WindowStatus.UNKNOWN)
actual fun observeIslandChargingResident(): StateFlow<Boolean> = MutableStateFlow(false)
actual fun setIslandChargingResident(resident: Boolean) {}
actual fun observeIslandDndNoPop(): StateFlow<Boolean> = MutableStateFlow(true)
actual fun setIslandDndNoPop(noPop: Boolean) {}
actual fun observeIslandSize(): StateFlow<Int> = MutableStateFlow(0)
actual fun setIslandSize(level: Int) {}
actual fun observeIslandWidthAdjust(): StateFlow<Int> = MutableStateFlow(0)
actual fun setIslandWidthAdjust(adjustDp: Int) {}
actual fun observeIslandA11yOverlay(): StateFlow<Boolean> = MutableStateFlow(false)
actual fun setIslandA11yOverlay(enabled: Boolean) {}
actual fun observeIslandA11yRunning(): StateFlow<Boolean> = MutableStateFlow(false)
actual fun observeIslandMascot(): StateFlow<Int> = MutableStateFlow(0)
actual fun setIslandMascot(mascot: Int) {}
actual fun observeIslandMascotAnimation(): StateFlow<Boolean> = MutableStateFlow(true)
actual fun setIslandMascotAnimation(enabled: Boolean) {}

actual fun pickIslandCustomMascot() {}
actual fun observeIslandCustomQuip(): StateFlow<String> = MutableStateFlow("")
actual fun setIslandCustomQuip(quip: String) {}
