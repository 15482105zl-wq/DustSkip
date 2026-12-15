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
    val automatorMode: Int = AutomatorMode.A11y.value,
    val enableMatch: Boolean = true,
    // 常驻通知保活默认开：没有前台服务锚点时进程切后台容易被系统冻结，
    // 无障碍随之被摘。老用户靠 statusServiceKeepAliveMigrated 一次性迁移打开。
    val enableStatusService: Boolean = true,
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
    // 朗读页静音设置：音量静音开关，开着时按音量上/下键停止播报。
    val volumeKeySilence: Boolean = true,
    // 触摸优化（特权版无障碍）：null=用户没手动选过，保持正在运行的那个，
    // 特权连接通断不自动翻转服务；true=手动开，特权连上时切特权版；
    // false=手动关，固定普通版。老用户已开特权版的靠 null 保持不动。
    val enablePrivilegedA11y: Boolean? = null,
    // 无障碍被系统外部摘掉后的自动重挂次数，持久化，进程重启不清零；
    // 稳定绑定满 60 秒或用户手动点开关才清零，最多重挂 3 次。
    val a11yRehangAttempts: Int = 0,
    // 重挂 3 次用完后的引导只弹一次，状态同步时不反复弹；清零计数时一并复位。
    val a11yRehangExhaustedNotified: Boolean = false,
    // 常驻通知保活一次性迁移标记：迁移跑过后不再自动打开，
    // 用户手动关掉常驻通知不会被迁移重新打开。
    val statusServiceKeepAliveMigrated: Boolean = false,
    // 分应用临时关闭无障碍的标记：临时关闭时置位，恢复绑定成功时清位；
    // 标记在时组件不在系统名单是咱们自己临时关的，自动路径可以加回去，
    // 不能当成用户手动关闭去清开启意图。
    val scopedTempShutdown: Boolean = false,
    // 无障碍被系统外部摘掉的标记：摘除时置位，重新绑定成功时清位；
    // 标记在时开启意图保留，回前台自动恢复，不清 enableAutomator。
    val a11yExternallyRemoved: Boolean = false,
    // 无障碍被系统外部摘掉后自动切到自动化的标记：记录当前自动化是自动兜底
    // 切过去的（不是用户手动选的），配合进程内冷却防两种模式来回横跳；
    // 自动切回无障碍或用户手动开关时清位。
    val autoSwitchedToAutomation: Boolean = false,
) {
    val useA11y
        get() = automatorMode == AutomatorMode.A11y.value

    val useAutomation
        get() = automatorMode == AutomatorMode.Automation.value
}
