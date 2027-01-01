package li.gkd.app.ui.app

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import li.gkd.app.ui.home.dashboardPlatformState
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
 * 权限真齐了才直接消费，之后权限再被撤回也不自动跳，
 * 跳广告页顶部权限卡仍是入口。
 */
@Composable
private fun SetupGuideAutoOpen(mainVm: MainViewModel) {
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val platform = dashboardPlatformState()
    val battery = ignoresBatteryOptimizations()
    // 首次引导只看跳广告自己的条件（无障碍或特权服务+电池），
    // 不逼开朗读的通知使用权：不用朗读的人不用开，朗读权限在朗读页自己开。
    val remaining = skipAdsPermissionRemaining(
        useA11y =
            AutomatorMode.entries.findOption(store.automatorMode) ==
                AutomatorMode.A11y,
        a11yEnabled = platform.a11yEnabled,
        privilegeReady = platform.privilegeReady,
        batteryUnrestricted = battery,
    )
    val topRoute = mainVm.navigator.topRoute
    LaunchedEffect(store.setupGuideAutoShown, battery, remaining, topRoute) {
        if (store.setupGuideAutoShown || battery == null) return@LaunchedEffect
        if (remaining == 0) {
            SettingsRepository.updateSettings {
                it.copy(setupGuideAutoShown = true)
            }
            return@LaunchedEffect
        }
        if (topRoute !is HomeRoute) return@LaunchedEffect
        mainVm.navigator.navigate(PermissionSetupRoute)
        SettingsRepository.updateSettings { it.copy(setupGuideAutoShown = true) }
    }
}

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
