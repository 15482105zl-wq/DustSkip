package li.gkd.app.ui.home

import li.gkd.app.permission.AppPermissionRestriction
import li.gkd.app.priv.PrivilegeCapabilities
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsStore
import li.gkd.app.ui.navigation.AppRoute
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.navigation.WorkModeRoute
import org.jetbrains.compose.resources.StringResource

/** Values supplied by Android services or the Desktop Android simulator. */
data class DashboardPlatformState(
    val a11yRunning: Boolean,
    val automationRunning: Boolean,
    val a11yEnabled: Boolean,
    val writeSecureSettings: Boolean,
    val partiallyDisabled: Boolean,
    val privilegeAvailable: Boolean,
    val privilegeStatus: DashboardPrivilegeStatus,
    val statusRunning: Boolean,
    val activityRunning: Boolean,
    val restricted: Boolean,
    val topAppId: String,
    val privilegeCapabilities: PrivilegeCapabilities? = null,
    val appRestrictions: Set<AppPermissionRestriction> = emptySet(),
    /** The privileged (touch-optimized) accessibility service is the bound one. */
    val privilegedA11yRunning: Boolean = false,
) {
    val serviceEnabled: Boolean
        get() = a11yRunning || automationRunning

    /**
     * 特权服务真连上、能力已查回（非 null）且 ADB 未受限，
     * 自动化模式才算有路可走。capabilities 为 null 是
     * 「还没查回来/查不到」，不是未受限，不能按就绪算，
     * 否则首帧假就绪会把首次引导永久消费掉。
     */
    val privilegeReady: Boolean
        get() = privilegeAvailable &&
            privilegeCapabilities?.restricted == false

    /**
     * 无障碍真绑定（服务已连接运行）才算就绪。a11yEnabled
     * 只是系统设置名单里勾着，服务可能被系统杀掉/还没绑上，
     * 名单勾着不等于跳广告真能跑。
     */
    val a11yReady: Boolean
        get() = a11yRunning

    fun subtitle(
        store: SettingsStore,
    ): StringResource =
        if (automationRunning) {
            Res.string.automation_running
        } else if (a11yRunning) {
            Res.string.a11y_running
        } else if (store.useA11y) {
            // 主动关掉跳广告时直接显示“已关闭”，不再按授权状态细分，
            // 否则没配对过的用户会看到“无障碍未授权”，像缺权限要去补。
            when {
                // 用户已主动关掉时状态行如实说已关闭，被清标记
                // 不卡在状态行上冒充当前状态。
                !store.enableAutomator -> Res.string.a11y_stopped
                store.a11yKilledBySystem -> Res.string.a11y_killed_by_system
                a11yEnabled -> Res.string.a11y_fault
                !writeSecureSettings -> Res.string.a11y_unauthorized
                partiallyDisabled -> Res.string.a11y_partially_disabled
                else -> Res.string.a11y_stopped
            }
        } else {
            when {
                !store.enableAutomator -> Res.string.automation_stopped
                !privilegeAvailable -> Res.string.automation_unauthorized
                partiallyDisabled -> Res.string.automation_partially_disabled
                else -> Res.string.automation_stopped
            }
        }

    fun authorizationRoute(
        enable: Boolean,
        store: SettingsStore,
    ): AppRoute? =
        when {
            enable && store.useA11y && !writeSecureSettings -> WorkModeRoute
            enable &&
                !store.useA11y &&
                (!privilegeAvailable || privilegeCapabilities?.restricted == true) ->
                PrivilegeServiceRoute
            else -> null
        }
}

@androidx.compose.runtime.Composable expect fun dashboardPlatformState(): DashboardPlatformState

/**
 * 跳广告还差几项条件：无障碍模式数主无障碍真绑定
 * （调用方传 [DashboardPlatformState.a11yReady]，不是设置
 * 名单里的 a11yEnabled），自动化模式数特权服务真就绪
 * （[DashboardPlatformState.privilegeReady]，能力未查回不算），
 * 电池两边都数。自动化模式以前只数电池，特权没连也报全部就绪，
 * 新装默认自动化的人照着引导走完还是开不了服务。
 * 电池状态还没回来（null）不计入，避免首帧误报。
 */
fun skipAdsPermissionRemaining(
    useA11y: Boolean,
    a11yEnabled: Boolean,
    privilegeReady: Boolean,
    batteryUnrestricted: Boolean?,
): Int =
    listOfNotNull(
            if (useA11y) a11yEnabled else privilegeReady,
            batteryUnrestricted,
        )
        .count { !it }

/** 首次引导自动打开的判定；只有真打开引导才消费标记。 */
enum class SetupGuideAutoOpenAction {
    /** 状态还没定（电池未回/不在首页），等下一次判定，不消费。 */
    Wait,

    /** 条件真差项且在首页：打开引导，打开后才置已显示标记。 */
    Open,

    /**
     * 已显示过，或当前条件已齐：什么都不做。条件已齐时
     * 绝不顺手把标记永久消费——首帧的「已齐」可能是能力
     * 未查回、无障碍未真绑定之类的假就绪，消费了之后
     * 真缺项时引导再也自动不出来。
     */
    None,
}

fun setupGuideAutoOpenAction(
    alreadyShown: Boolean,
    batteryUnrestricted: Boolean?,
    remaining: Int,
    onHome: Boolean,
): SetupGuideAutoOpenAction = when {
    alreadyShown -> SetupGuideAutoOpenAction.None
    batteryUnrestricted == null -> SetupGuideAutoOpenAction.Wait
    remaining == 0 -> SetupGuideAutoOpenAction.None
    !onHome -> SetupGuideAutoOpenAction.Wait
    else -> SetupGuideAutoOpenAction.Open
}
