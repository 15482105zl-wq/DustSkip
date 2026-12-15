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
import kotlinx.coroutines.launch
import li.gkd.app.appScope
import li.gkd.app.logging.LogUtils
import kotlinx.coroutines.withContext
import androidx.core.app.NotificationManagerCompat
import com.pilot51.voicenotify.Service
import com.pilot51.voicenotify.prefs.PreferenceHelper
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

/** Companion-service list state, kept in a flow so it refreshes with [RefreshPermissions]. */
private object CompanionServiceState {
    private val mutableFlow = MutableStateFlow(check())
    val flow: StateFlow<Boolean> = mutableFlow

    fun refresh() {
        mutableFlow.value = check()
    }

    private fun check(): Boolean =
        li.gkd.app.service.CompanionServiceController.isListed()
}

@Composable
actual fun companionServiceEnabled(): Boolean {
    val enabled by CompanionServiceState.flow.collectAsStateWithLifecycle()
    return enabled
}

actual fun observeVoiceNotifyRunning(): StateFlow<Boolean> = Service.isRunning

actual fun observeVoiceNotifySuspended(): StateFlow<Boolean> = Service.isSuspendedFlow

actual fun toggleVoiceNotifySuspend(): PlatformResult<Boolean> =
    PlatformResult.Success(Service.toggleSuspend())

// 摇动静音：shake_threshold 只表示开关（0 = 关），生效阈值由灵敏度滑条现算（默认灵敏度 70 → 阈值 30）；
// DataStore 的键和流都留在 VN 模块里，这里只调它暴露的纯类型接口（不碰 Preferences.Key）。
actual fun observeShakeThreshold(): StateFlow<Int> =
    PreferenceHelper.observeShakeThreshold()

actual fun observeShakeSensitivity(): StateFlow<Int> =
    PreferenceHelper.observeShakeSensitivity()

actual fun setShakeMuteEnabled(enabled: Boolean) =
    PreferenceHelper.setShakeMuteEnabled(enabled)

actual fun setShakeSensitivity(sensitivity: Int) =
    PreferenceHelper.setShakeSensitivity(sensitivity)

@Composable
actual fun RefreshPermissions() {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            withContext(Dispatchers.IO) {
                while (isActive) {
                    PermissionStates.refreshAll()
                    NotificationListenerState.refresh()
                    CompanionServiceState.refresh()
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

private var lastVoiceNotifyRebindAt = 0L

actual fun requestVoiceNotifyRebind() {
    if (Service.isRunning.value) return
    if (!NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName)) {
        return
    }
    val now = System.currentTimeMillis()
    if (now - lastVoiceNotifyRebindAt < 30_000L) return
    lastVoiceNotifyRebindAt = now
    android.service.notification.NotificationListenerService.requestRebind(
        android.content.ComponentName(app, Service::class.java)
    )
}

actual fun requestVoiceNotifyRebindManual() {
    if (Service.isRunning.value) return
    val component = android.content.ComponentName(app, Service::class.java)
    fun authorized() =
        NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName)
    if (!authorized()) return
    // 手动点击才走完整链：先请系统重绑，等约 3 秒；
    // 还没运行就把朗读组件禁用再启用一次；仍不行跳通知使用权页，
    // 提示关掉再打开。组件切换前确认授权没有丢。
    android.service.notification.NotificationListenerService.requestRebind(component)
    appScope.launch {
        delay(3000)
        if (Service.isRunning.value || !authorized()) return@launch
        LogUtils.i("voiceNotify manual rebind: toggle component")
        runCatching {
            val pm = app.packageManager
            pm.setComponentEnabledSetting(
                component,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
            pm.setComponentEnabledSetting(
                component,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
        }.onFailure { LogUtils.e("voiceNotify component toggle failed", it) }
        delay(3000)
        if (Service.isRunning.value || !authorized()) return@launch
        ToastUtils.show(
            Res.string.voice_notify_rebind_manual_guide.getSync(),
            forced = true,
        )
        runCatching {
            val intent =
                android.content.Intent(
                    android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                ).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    val args = android.os.Bundle().apply {
                        putString(
                            ":settings:fragment_args_key",
                            component.flattenToShortString(),
                        )
                    }
                    putExtra(":settings:show_fragment_args", args)
                }
            app.startActivity(intent)
        }.onFailure { LogUtils.e("open notification listener settings failed", it) }
    }
}

actual fun setPrivilegedA11yEnabled(enabled: Boolean) {
    li.gkd.app.settings.SettingsRepository.updateSettings {
        it.copy(enablePrivilegedA11y = enabled)
    }
    li.gkd.app.service.switchA11yServiceForPrivilegeChange()
}

actual fun dynamicColorAvailable() = AndroidTarget.S
