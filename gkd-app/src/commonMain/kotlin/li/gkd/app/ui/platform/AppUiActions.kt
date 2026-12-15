package li.gkd.app.ui.platform

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.platform.PlatformResult

@Composable expect fun privilegeAvailable(): Boolean

/** Null until the system has reported its battery optimization setting. */
@Composable expect fun ignoresBatteryOptimizations(): Boolean?

/**
 * Whether the system notification-listener access is granted to this app.
 * Read through a flow so the value refreshes when [RefreshPermissions] runs
 * after returning from system settings; the check itself is the same one
 * VoiceNotify's MainScreen uses
 * (NotificationManagerCompat.getEnabledListenerPackages contains this package).
 */
@Composable expect fun notificationListenerEnabled(): Boolean

/**
 * Whether the companion accessibility service is in the system's enabled list.
 * In automation mode it is the only volume-key receiver: if it was never added
 * (privilege never connected), volume-key silence has no receiver at all.
 * Read through a flow so the value refreshes when [RefreshPermissions] runs.
 */
@Composable expect fun companionServiceEnabled(): Boolean

/** VoiceNotify service running state, read-only (Service.isRunning). */
expect fun observeVoiceNotifyRunning(): StateFlow<Boolean>

/** VoiceNotify service suspended state, read-only (Service.isSuspendedFlow). */
expect fun observeVoiceNotifySuspended(): StateFlow<Boolean>

/** Toggles VoiceNotify's suspended state, as its own status row does. */
expect fun toggleVoiceNotifySuspend(): PlatformResult<Boolean>

/** VoiceNotify shake-to-silence switch state (shake_threshold, 0 = off; only on/off matters). */
expect fun observeShakeThreshold(): StateFlow<Int>

/** Shake sensitivity slider position (0..100, default 70); threshold = 100 - sensitivity, min 10. */
expect fun observeShakeSensitivity(): StateFlow<Int>

/** Enables/disables shake-to-silence; enabling restores the threshold from the sensitivity slider. */
expect fun setShakeMuteEnabled(enabled: Boolean)

/** Sets the shake sensitivity slider position (0..100); updates the threshold when enabled. */
expect fun setShakeSensitivity(sensitivity: Int)

@Composable expect fun RefreshPermissions()

expect fun openAppDetails()

/** Success indicates whether a launcher activity was found and handed to the OS. */
expect fun UiHost.launchApp(appId: String): PlatformResult<Boolean>

expect suspend fun openRecents()

expect fun openA11ySettings()

expect fun switchAutomator()

/**
 * Notification reading is authorized but the listener is not bound (common
 * after reboot on some ROMs): ask the system to rebind instead of waiting.
 * Throttled internally; no-op when unauthorized or already running.
 */
expect fun requestVoiceNotifyRebind()

/**
 * Manual tap on the reading switch while authorized but not running:
 * requestRebind, wait about 3s, toggle the listener component
 * disabled/enabled, and finally open notification access settings.
 */
expect fun requestVoiceNotifyRebindManual()

/** Manual touch-optimization choice; applies the accessibility handover. */
expect fun setPrivilegedA11yEnabled(enabled: Boolean)

expect fun dynamicColorAvailable(): Boolean
