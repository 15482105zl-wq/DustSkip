package li.gkd.app.settings

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import li.gkd.app.app.AppGroupFlags
import li.gkd.app.app.AppSort
import li.gkd.app.rule.RuleDisplayMode
import li.gkd.app.rule.RuleSort
import li.gkd.app.snapshot.SnapshotDisplayMode

@Serializable
data class SettingsStore(
    val enableAutomator: Boolean = false,
    // New installs default to automation; a saved choice is never overwritten.
    val automatorMode: Int = AutomatorMode.Automation.value,
    val enableMatch: Boolean = true,
    val enableStatusService: Boolean = false,
    val enableStatusOverlay: Boolean = true,
    val excludeFromRecents: Boolean = false,
    val captureScreenshot: Boolean = false,
    val screenshotTargetAppId: String = "",
    val screenshotEventSelector: String = "",
    val httpServerPort: Int = 8888,
    val updateSubsInterval: Long = SubscriptionUpdateInterval.Daily,
    val captureVolumeChange: Boolean = false,
    val toastWhenClick: Boolean = true,
    val actionToast: String = "GKD",
    val autoClearMemorySubs: Boolean = false,
    val hideSnapshotStatusBar: Boolean = false,
    val autoSaveSnapshotToDownloads: Boolean = false,
    val enableDarkTheme: Boolean? = null,
    val languageTag: String? = null,
    // 仅桌面端使用：Android 侧固定绿色主题，不读这个值（见 Theme.kt）。
    val enableDynamicColor: Boolean = true,
    val useSystemToast: Boolean = false,
    val useCustomNotifText: Boolean = false,
    val useCustomNotifSubtitle: Boolean = false,
    val customNotifTitle: String = "GKD",
    val customNotifText: String = "",
    val appSort: Int = AppSort.ByUsedTime.value,
    val showBlockApp: Boolean = true,
    val appRuleSort: Int = RuleSort.ByDefault.value,
    val appRuleSummaryDisplayMode: Int = RuleDisplayMode.Flat.value,
    val subsAppRuleDisplayMode: Int = RuleDisplayMode.Flat.value,
    val subsAppSort: Int = AppSort.ByUsedTime.value,
    val subsCategorySort: Int = AppSort.ByUsedTime.value,
    val subsAppShowUninstall: Boolean = false,
    val subsAppGroupType: Int = AppGroupFlags.Installed,
    val subsCategoryGroupType: Int = AppGroupFlags.Installed,
    val subsAppShowBlock: Boolean = false,
    val subsCategoryShowBlock: Boolean = false,
    val subsExcludeSort: Int = AppSort.ByUsedTime.value,
    val subsExcludeShowBlockApp: Boolean = true,
    val subsExcludeShowInnerDisabledApp: Boolean = true,
    val enableBlockA11yAppList: Boolean = false,
    val blockA11yAppListFollowMatch: Boolean = true,
    @SerialName("a11yAppSort") val serviceScopeAppSort: Int = AppSort.ByUsedTime.value,
    val appGroupType: Int = AppGroupFlags.Installed,
    @SerialName("a11yAppGroupType") val serviceScopeAppGroupType: Int = appGroupType,
    val subsExcludeAppGroupType: Int = appGroupType,
    val showDisabledRule: Boolean = true,
    val snapshotDisplayMode: Int = SnapshotDisplayMode.ByTime.value,
    // 简化方案草稿 v1：首次打开自动进引导页的机会是否已消费过（只进一次）
    val setupGuideAutoShown: Boolean = false,
    // 触摸优化（特权版无障碍）：null=用户没手动选过，保持正在运行的那个，
    // 特权连接通断不自动翻转服务；true=手动开，特权连上时切特权版；
    // false=手动关，固定普通版。老用户已开特权版的靠 null 保持不动。
    val enablePrivilegedA11y: Boolean? = null,
    // Last successful subscription update check (epoch millis, 0 = never).
    val lastSubsUpdateSuccessAt: Long = 0L,
    // 无障碍被系统清空的次数与最近一次时间戳（按 settings dump 最后写入者判断，
    // 第一次就处理）。状态落盘，重启后首页状态行仍对。
    val a11yExternalCloseCount: Int = 0,
    val a11yExternalCloseLastAt: Long = 0L,
    val a11yKilledBySystem: Boolean = false,
    // 提示每次安装只弹一次（高级页可重置）；pending 表示已触发但还没弹出来，
    // 应用不在前台时先记下，下次打开再弹。
    val a11yKilledNoticeShown: Boolean = false,
    val a11yKilledNoticePending: Boolean = false,
    val a11yKilledNoticeSwitched: Boolean = false,
    // 最后写入 enabled_accessibility_services 的包名，读不到为 null，提示里显示真正的改动者。
    val a11yKilledBySource: String? = null,
) {
    val useA11y
        get() = automatorMode == AutomatorMode.A11y.value

    val useAutomation
        get() = automatorMode == AutomatorMode.Automation.value
}
