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

/** VoiceNotify service running state, read-only (Service.isRunning). */
expect fun observeVoiceNotifyRunning(): StateFlow<Boolean>

/** VoiceNotify service suspended state, read-only (Service.isSuspendedFlow). */
expect fun observeVoiceNotifySuspended(): StateFlow<Boolean>

/** Toggles VoiceNotify's suspended state, as its own status row does. */
expect fun toggleVoiceNotifySuspend(): PlatformResult<Boolean>

@Composable expect fun RefreshPermissions()

expect fun openAppDetails()

/** Success indicates whether a launcher activity was found and handed to the OS. */
expect fun UiHost.launchApp(appId: String): PlatformResult<Boolean>

expect suspend fun openRecents()

expect fun openA11ySettings()

expect fun switchAutomator()

expect fun dynamicColorAvailable(): Boolean
