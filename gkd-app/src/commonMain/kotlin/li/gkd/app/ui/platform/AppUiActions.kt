package li.gkd.app.ui.platform

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.StateFlow
import com.dustan.skipread.island.IslandLogic
import li.gkd.app.platform.PlatformResult

@Composable expect fun privilegeAvailable(): Boolean

/** Null until the system has reported its battery optimization setting. */
@Composable expect fun ignoresBatteryOptimizations(): Boolean?

/**
 * Whether the system notification-listener access is granted to this app.
 * Read through a flow so the value refreshes when [RefreshPermissions] runs
 * after returning from system settings; the check itself is
 * NotificationManagerCompat.getEnabledListenerPackages contains this package.
 */
@Composable expect fun notificationListenerEnabled(): Boolean

/** Reading listener bound state (SpeakService.isRunning). */
expect fun observeSpeakRunning(): StateFlow<Boolean>

/** Reading master switch (Prefs.masterEnabled), true = reading on. */
expect fun observeSpeakMasterEnabled(): StateFlow<Boolean>

/** Flips the reading master switch; pausing stops speech at once. */
expect fun toggleSpeakMaster(): PlatformResult<Boolean>

/** True while an utterance is being spoken (test playback included). */
expect fun observeSpeakSpeaking(): StateFlow<Boolean>

/** Stops the current utterance; queued ones still speak. */
expect fun stopSpeakCurrent()

/** Stops the current utterance and clears the queue. */
expect fun stopSpeakAll()

/** 按音量键就停 switch (volume-change stop, no key interception). */
expect fun observeSpeakVolumeStop(): StateFlow<Boolean>

expect fun setSpeakVolumeStop(enabled: Boolean)

/** 摇一摇就停 switch. */
expect fun observeSpeakShakeStop(): StateFlow<Boolean>

expect fun setSpeakShakeStop(enabled: Boolean)

/** Shake sensitivity slider position (0..100, default 80); threshold = 100 - sensitivity. */
expect fun observeShakeSensitivity(): StateFlow<Int>

expect fun setShakeSensitivity(sensitivity: Int)

/** How many apps are ticked for reading. */
expect fun observeSpeakSelectedCount(): StateFlow<Int>

/** True when old checked apps could not be imported; prompt to re-check. */
expect fun speakLegacyImportFailed(): Boolean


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
expect fun requestSpeakRebind()

/** Manual touch-optimization choice; applies the accessibility handover. */
expect fun setPrivilegedA11yEnabled(enabled: Boolean)
/**
 * Manual tap on the reading switch while authorized but not running:
 * requestRebind, wait about 3s, toggle the listener component
 * disabled/enabled, and finally open notification access settings.
 */
expect fun requestSpeakRebindManual()

expect fun dynamicColorAvailable(): Boolean

/** Dust 岛仅安卓可用；Desktop 开发宿主整页禁用并说明。 */
expect fun islandSupported(): Boolean
/** Dust 岛独立开关（默认关），与朗读互不影响。 */
expect fun observeIslandEnabled(): StateFlow<Boolean>
expect fun setIslandEnabled(enabled: Boolean)
/** 岛需要的悬浮窗权限是否已开；flow 订阅，授权页返回即刷新。 */
@Composable expect fun islandOverlayGranted(): Boolean
/** 打开悬浮窗权限设置页（不强迫，用户自己开）。 */
expect fun openIslandOverlaySettings()
/** 挖孔微调 offsetX/offsetY（dp）。 */
expect fun observeIslandOffset(): StateFlow<Pair<Int, Int>>
expect fun setIslandOffset(xDp: Int, yDp: Int)
/** 试弹一下预览岛；无悬浮窗权限或正有真实通知显示时返回 false，不干扰真实通知。 */
expect fun islandPreview(title: String, body: String): Boolean
/** 试弹并说明被挡原因（常驻占屏/抑制/没权限）。 */
expect fun islandPreviewWithReason(
    title: String,
    body: String,
): IslandLogic.PreviewResult
/** 岛窗口真状态（实际建成的层级/失败），岛页与首页不假报已开启。 */
expect fun observeIslandWindowStatus(): StateFlow<IslandLogic.WindowStatus>
/** 充电时一直显示开关（默认关=插电弹一下）。 */
expect fun observeIslandChargingResident(): StateFlow<Boolean>
expect fun setIslandChargingResident(resident: Boolean)
expect fun observeIslandDndNoPop(): StateFlow<Boolean>
expect fun setIslandDndNoPop(noPop: Boolean)
/** 岛大小档位：0 默认 / 1 大 / 2 超大。 */
expect fun observeIslandSize(): StateFlow<Int>
expect fun setIslandSize(level: Int)
/** 岛左右加宽微调（dp）：正数两边放长、负数两边放窄，与大小档位并存。 */
expect fun observeIslandWidthAdjust(): StateFlow<Int>
expect fun setIslandWidthAdjust(adjustDp: Int)
/** 岛无障碍悬浮窗开关（默认关）：开了走无障碍层盖横幅，关了回普通悬浮窗。 */
expect fun observeIslandA11yOverlay(): StateFlow<Boolean>
expect fun setIslandA11yOverlay(enabled: Boolean)
/** 无障碍服务是否正在运行（岛页权限行状态）。 */
expect fun observeIslandA11yRunning(): StateFlow<Boolean>
/** 常驻形象：0 关（默认）/ 1 小男孩 / 2 Waller B / 3 小猫 / 4 桃子。 */
expect fun observeIslandMascot(): StateFlow<Int>
expect fun setIslandMascot(mascot: Int)
/** 形象动画开关（默认开）：呼吸浮动，关了静止。 */
expect fun observeIslandMascotAnimation(): StateFlow<Boolean>
expect fun setIslandMascotAnimation(enabled: Boolean)

/** 自定义形象：选图存本地并选中；调侃词自定义或默认。 */
expect fun pickIslandCustomMascot()
expect fun observeIslandCustomQuip(): StateFlow<String>
expect fun setIslandCustomQuip(quip: String)
