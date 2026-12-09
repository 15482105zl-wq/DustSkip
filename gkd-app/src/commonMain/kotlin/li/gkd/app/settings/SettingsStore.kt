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
    val actionToast: String = "DustanSkip",
    val autoClearMemorySubs: Boolean = false,
    val hideSnapshotStatusBar: Boolean = false,
    val autoSaveSnapshotToDownloads: Boolean = false,
    val enableDarkTheme: Boolean? = null,
    val languageTag: String? = null,
    val enableDynamicColor: Boolean = false,
    val useSystemToast: Boolean = false,
    val useCustomNotifText: Boolean = false,
    val useCustomNotifSubtitle: Boolean = false,
    val customNotifTitle: String = "DustanSkip",
    val customNotifText: String = "",
    val updateChannel: Int = UpdateChannel.Stable.value,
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
    val subsPowerWarn: Boolean = true,
    val enableBlockA11yAppList: Boolean = false,
    val blockA11yAppListFollowMatch: Boolean = true,
    @SerialName("a11yAppSort") val serviceScopeAppSort: Int = AppSort.ByUsedTime.value,
    val appGroupType: Int = AppGroupFlags.Installed,
    @SerialName("a11yAppGroupType") val serviceScopeAppGroupType: Int = appGroupType,
    val subsExcludeAppGroupType: Int = appGroupType,
    val showDisabledRule: Boolean = true,
    val snapshotDisplayMode: Int = SnapshotDisplayMode.ByTime.value,
    // 通知朗读（DustanSkip新增）：全部带默认值，旧数据解码走默认，序列化兼容
    val notifReaderEnabled: Boolean = false,
    val notifReaderAppIds: Set<String> = emptySet(),
    val notifReaderReadMode: Int = 0,
    val notifReaderSpeed: Float = 1.0f,
    val notifReaderPitch: Float = 1.0f,
    val notifReaderFollowMediaVolume: Boolean = true,
    val notifReaderQuietHoursEnabled: Boolean = false,
    val notifReaderQuietStartMin: Int = 1380,
    val notifReaderQuietEndMin: Int = 420,
    val notifReaderShakeToMute: Boolean = false,
    val notifReaderMaxLength: Int = 500,
    val notifReaderReadWhenScreenOff: Boolean = true,
    val notifReaderReadWhenScreenOn: Boolean = true,
    val notifReaderHeadsetOnly: Boolean = false,
    val notifReaderSkipInSilent: Boolean = false,
    val notifReaderTemplate: String = "",
    // v2 一次性迁移标记：已装 v1 的用户也按 v2 默认值纠正（振动也读、夜间免打扰关、长度 500）。
    val notifReaderDefaultsV2Applied: Boolean = false,
    // 一站式权限引导是否已完成（首次打开走引导，跳过也算完成，可在功能页重开）。
    val onboardingCompleted: Boolean = false,
) {
    val useA11y
        get() = automatorMode == AutomatorMode.A11y.value

    val useAutomation
        get() = automatorMode == AutomatorMode.Automation.value
}
