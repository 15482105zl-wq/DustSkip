package li.gkd.app.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import androidx.core.app.NotificationManagerCompat
import com.pilot51.voicenotify.Service
import com.pilot51.voicenotify.prefs.DataStoreManager.getPrefStateFlow
import com.pilot51.voicenotify.prefs.DataStoreManager.setPref
import com.pilot51.voicenotify.prefs.PreferenceHelper.DEFAULT_SHAKE_SENSITIVITY
import com.pilot51.voicenotify.prefs.PreferenceHelper.DEFAULT_SHAKE_THRESHOLD
import com.pilot51.voicenotify.prefs.PreferenceHelper.KEY_SHAKE_SENSITIVITY
import com.pilot51.voicenotify.prefs.PreferenceHelper.KEY_SHAKE_THRESHOLD
import com.pilot51.voicenotify.prefs.PreferenceHelper.shakeThresholdForSensitivity
import li.gkd.app.app
import li.gkd.app.permission.PermissionStates
import li.gkd.app.platform.PlatformResult
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.resources.*
import li.gkd.app.service.switchAutomatorService
import li.gkd.app.util.AndroidTarget
import li.gkd.app.util.IntentUtils
import li.gkd.app.util.ToastUtils

@Composable
actual fun privilegeAvailable() = privilegeContextFlow.collectAsStateWithLifecycle().value != null

@Composable
actual fun ignoresBatteryOptimizations() =
    PermissionStates.ignoreBatteryOptimizations.checks.collectAsStateWithLifecycle().value?.granted

/** Notification-listener access, kept in a flow so it refreshes with [RefreshPermissions]. */
private object NotificationListenerState {
    private val mutableFlow = MutableStateFlow(check())
    val flow: StateFlow<Boolean> = mutableFlow

    fun refresh() {
        mutableFlow.value = check()
    }

    private fun check(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName)
}

@Composable
actual fun notificationListenerEnabled(): Boolean {
    val enabled by NotificationListenerState.flow.collectAsStateWithLifecycle()
    return enabled
}

actual fun observeVoiceNotifyRunning(): StateFlow<Boolean> = Service.isRunning

actual fun observeVoiceNotifySuspended(): StateFlow<Boolean> = Service.isSuspendedFlow

actual fun toggleVoiceNotifySuspend(): PlatformResult<Boolean> =
    PlatformResult.Success(Service.toggleSuspend())

// 摇动静音：阈值就是 VN 的 shake_threshold（默认 100，0 = 关），灵敏度滑条另存一个键。
private val shakeThresholdFlow =
    getPrefStateFlow(KEY_SHAKE_THRESHOLD, DEFAULT_SHAKE_THRESHOLD)
private val shakeSensitivityFlow =
    getPrefStateFlow(KEY_SHAKE_SENSITIVITY, DEFAULT_SHAKE_SENSITIVITY)

actual fun observeShakeThreshold(): StateFlow<Int> = shakeThresholdFlow

actual fun observeShakeSensitivity(): StateFlow<Int> = shakeSensitivityFlow

actual fun setShakeMuteEnabled(enabled: Boolean) {
    setPref(
        KEY_SHAKE_THRESHOLD,
        if (enabled) shakeThresholdForSensitivity(shakeSensitivityFlow.value) else 0,
    )
}

actual fun setShakeSensitivity(sensitivity: Int) {
    val value = sensitivity.coerceIn(0, 100)
    setPref(KEY_SHAKE_SENSITIVITY, value)
    if (shakeThresholdFlow.value > 0) {
        setPref(KEY_SHAKE_THRESHOLD, shakeThresholdForSensitivity(value))
    }
}

@Composable
actual fun RefreshPermissions() {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            withContext(Dispatchers.IO) {
                while (isActive) {
                    PermissionStates.refreshAll()
                    NotificationListenerState.refresh()
                    delay(1000)
                }
            }
        }
    }
}

actual fun openAppDetails() {
    IntentUtils.openAppDetailsSettings()
}

actual fun UiHost.launchApp(appId: String): PlatformResult<Boolean> {
    val intent =
        packageManager.getLaunchIntentForPackage(appId) ?: return PlatformResult.Success(false)
    startActivity(intent)
    return PlatformResult.Success(true)
}

actual suspend fun openRecents() {
    val context = privilegeContextFlow.value
    if (context?.keyevent(android.view.KeyEvent.KEYCODE_APP_SWITCH) != true) {
        ToastUtils.show(Res.string.recents_lock_manual_hint.getSync())
    }
}

actual fun openA11ySettings() {
    IntentUtils.openA11ySettings()
}

actual fun switchAutomator() {
    switchAutomatorService()
}

actual fun dynamicColorAvailable() = AndroidTarget.S
