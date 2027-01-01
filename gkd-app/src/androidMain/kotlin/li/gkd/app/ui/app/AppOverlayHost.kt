package li.gkd.app.ui.app

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import li.gkd.app.MainActivity
import li.gkd.app.model.findOption
import li.gkd.app.priv.AutomationService
import li.gkd.app.priv.uiAutomationOccupiedFlow
import li.gkd.app.resources.*
import li.gkd.app.service.A11yService
import li.gkd.app.settings.AutomatorMode
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkPlatformWarningDialogs
import li.gkd.app.ui.home.SetupGuideAutoOpenAction
import li.gkd.app.ui.home.dashboardPlatformState
import li.gkd.app.ui.home.setupGuideAutoOpenAction
import li.gkd.app.ui.home.skipAdsPermissionRemaining
import li.gkd.app.ui.navigation.HomeRoute
import li.gkd.app.ui.navigation.PermissionSetupRoute
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.navigation.WorkModeRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.copyText

@Composable
fun AppOverlayHost() {
    val activity = LocalUiHost.current
    val mainVm = activity.mainVm
    // DustSkip：打开软件不弹使用声明（boss 定），条款在关于页可见
    SetupGuideAutoOpen(mainVm)
    // Sheet
    mainVm.subsSheet.Render()

    // Dialog
    A11yKilledNotice(mainVm)
    PlatformWarnings()
    mainVm.dialogRequests.Render()
    mainVm.updateStatus?.UpgradeDialog()
    mainVm.subsLinkDialog.Render()
    mainVm.ruleGroupState.Render(
        navigator = mainVm.navigator,
        openSubscription = mainVm.subsSheet::show,
        ruleControl = mainVm.ruleControlDialog,
        confirmDelete = mainVm::confirmDelete,
    )
    mainVm.ruleControlDialog.Render()
    mainVm.textDialog.Render(onCopy = ::copyText)
    mainVm.shareLog.Render(activity)
}

/**
 * DustSkip 简化第一批（草稿 v1）：首次打开且权限没齐时直接进引导页。
 * 电池状态首次刷新前是 null，等它有值再算，避免首帧误判。
 * 只消费一次，但必须真把引导页打开了才消费：不在首页（深链/恢复的
 * 页面）时不置标记，等回到首页再进，不把唯一一次机会白白吃掉。
 * 条件已齐也不消费标记：首帧「已齐」可能是特权能力还没查回、
 * 无障碍名单勾着但服务没真绑定之类的假就绪，永久消费后真缺项
 * 时引导再也自动不出来。判定前留一小段沉降窗：能力查询和
 * 无障碍绑定都是异步的，窗内状态变齐就取消打开，不误弹已配好
 * 的用户；窗内用户离开首页同样取消（effect 随路由重启）。
 */
@Composable
private fun SetupGuideAutoOpen(mainVm: MainViewModel) {
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val platform = dashboardPlatformState()
    val battery = ignoresBatteryOptimizations()
    // 首次引导只看跳广告自己的条件（无障碍或特权服务+电池），
    // 不逼开朗读的通知使用权：不用朗读的人不用开，朗读权限在朗读页自己开。
    // 无障碍数真绑定（a11yReady），特权数能力查回且未受限
    // （privilegeReady），名单勾着/能力未回都不算就绪。
    val remaining = skipAdsPermissionRemaining(
        useA11y =
            AutomatorMode.entries.findOption(store.automatorMode) ==
                AutomatorMode.A11y,
        a11yEnabled = platform.a11yReady,
        privilegeReady = platform.privilegeReady,
        batteryUnrestricted = battery,
    )
    val topRoute = mainVm.navigator.topRoute
    LaunchedEffect(store.setupGuideAutoShown, battery, remaining, topRoute) {
        val action = setupGuideAutoOpenAction(
            alreadyShown = store.setupGuideAutoShown,
            batteryUnrestricted = battery,
            remaining = remaining,
            onHome = topRoute is HomeRoute,
        )
        if (action != SetupGuideAutoOpenAction.Open) {
            return@LaunchedEffect
        }
        delay(SETUP_GUIDE_SETTLE_MS)
        mainVm.navigator.navigate(PermissionSetupRoute)
        SettingsRepository.updateSettings { it.copy(setupGuideAutoShown = true) }
    }
}

/** 首次引导判定沉降窗：等特权能力查询/无障碍绑定落定再决定弹不弹。 */
private const val SETUP_GUIDE_SETTLE_MS = 1_200L

/** 无障碍被系统反复关闭的提示：每次安装只弹一次，高级页可重置。 */
@Composable
private fun A11yKilledNotice(mainVm: MainViewModel) {
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    LaunchedEffect(store.a11yKilledNoticePending) {
        if (!store.a11yKilledNoticePending) return@LaunchedEffect
        val switched = store.a11yKilledNoticeSwitched
        val source = store.a11yKilledBySource
        // 先落盘标记再弹，保证只弹一次。
        SettingsRepository.updateSettings {
            it.copy(a11yKilledNoticePending = false, a11yKilledNoticeShown = true)
        }
        // 真正的改动者是安全中心才说安全中心，其他包名如实写包名，读不到写未知。
        val body =
            when {
                source == "com.vivo.safecenter" || source == "com.iqoo.secure" ->
                    if (switched) Res.string.a11y_killed_switched.getSync()
                    else Res.string.a11y_killed_not_switched.getSync()
                source != null ->
                    if (switched) Res.string.a11y_killed_other_switched.getSync(source)
                    else Res.string.a11y_killed_other_not_switched.getSync(source)
                else ->
                    if (switched) Res.string.a11y_killed_unknown_switched.getSync()
                    else Res.string.a11y_killed_unknown_not_switched.getSync()
            }
        val lastChanger =
            if (source != null) Res.string.a11y_killed_last_changer.getSync(source)
            else Res.string.a11y_killed_last_changer_unknown.getSync()
        val goWorkMode =
            mainVm.dialogRequests.confirm(
                title = Res.string.a11y_killed_by_system.getSync(),
                text = body + "\n" + lastChanger + "\n\n" +
                    Res.string.a11y_killed_manual_hint.getSync(),
                confirmText = Res.string.a11y_killed_go_work_mode.getSync(),
                dismissText = Res.string.action_understood.getSync(),
            )
        if (goWorkMode) mainVm.navigator.navigate(WorkModeRoute)
    }
}

private val accessRestrictedSettingsShowFlow = MutableStateFlow(false)

fun showAccessRestrictedSettingsDialog() {
    accessRestrictedSettingsShowFlow.value = true
}

private fun dismissAccessRestrictedSettingsDialog() {
    accessRestrictedSettingsShowFlow.value = false
}

@Composable
private fun PlatformWarnings() {
    val mainVm = (androidx.activity.compose.LocalActivity.current as MainActivity).mainVm
    val a11y by A11yService.isRunning.collectAsStateWithLifecycle()
    val restricted by accessRestrictedSettingsShowFlow.collectAsStateWithLifecycle()
    val occupied by uiAutomationOccupiedFlow.collectAsStateWithLifecycle()
    GkPlatformWarningDialogs(
        restricted,
        a11y,
        mainVm.navigator.topRoute is PrivilegeServiceRoute,
        occupied,
        ::dismissAccessRestrictedSettingsDialog,
        { mainVm.navigator.navigate(PrivilegeServiceRoute) },
        { ToastUtils.show(Res.string.permission_reauthorize_to_unrestrict.getSync()) },
        AutomationService::dismissOccupiedWarning,
    )
}
