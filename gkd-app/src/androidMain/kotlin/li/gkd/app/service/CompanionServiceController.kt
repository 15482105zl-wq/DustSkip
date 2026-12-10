package li.gkd.app.service

import android.provider.Settings
import com.google.android.accessibility.selecttospeak.SelectToSpeakServiceCompanion
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import li.gkd.app.app
import li.gkd.app.appScope
import li.gkd.app.logging.LogUtils
import li.gkd.app.matching.input.topTaskAppId
import li.gkd.app.permission.PermissionStates
import li.gkd.app.platform.overlay.KeepAliveOverlayCoordinator
import li.gkd.app.priv.uiAutomationFlow
import li.gkd.app.settings.AppScopePolicy
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.util.componentName

object CompanionServiceController {
    private val component by lazy { SelectToSpeakServiceCompanion::class.componentName }

    @Volatile private var requested = false
    private var overlayJob: Job? = null

    val instanceFlow: StateFlow<SelectToSpeakServiceCompanion?>
        field = MutableStateFlow(null)

    fun onConnected(service: SelectToSpeakServiceCompanion) {
        // 系统会在开机、应用更新后自行重绑已启用的配套服务，那时本进程刚启动，
        // 内存里的 requested 还是 false——不能凭它直接 disableSelf，否则配套服务
        // 每次重启/更新后都会把自己关掉，音量键也就再也拦不到。
        // 只登记实例、让 update() 按实时状态决定去留；不想要时 update() 自己会关。
        instanceFlow.value = service
        overlayJob?.cancel()
        overlayJob =
            appScope.launch(start = CoroutineStart.UNDISPATCHED) {
                KeepAliveOverlayCoordinator.acquireAccessibility(
                    KeepAliveOverlayCoordinator.Source.Companion,
                    service,
                )
            }
        LogUtils.i("Companion connected")
        update()
    }

    fun onDisconnected(service: SelectToSpeakServiceCompanion) {
        if (instanceFlow.value === service) {
            instanceFlow.value = null
            overlayJob?.cancel()
            overlayJob = null
            KeepAliveOverlayCoordinator.releaseAccessibilityAfterHandoff(
                KeepAliveOverlayCoordinator.Source.Companion,
                service,
            )
            LogUtils.i("Companion disconnected")
        }
    }

    fun update() = launchServiceControl {
        val settings = SettingsRepository.settings.value
        val appId = topTaskAppId
        val stopReason =
            when {
                !settings.useAutomation -> "not_automation_mode"
                !settings.enableAutomator -> "automator_disabled"
                uiAutomationFlow.value == null -> "no_automator_session"
                AppScopePolicy.blocksCompanion(
                    settings,
                    SettingsRepository.companionScopeAppList.value,
                    appId,
                ) -> "app_scope"
                else -> null
            }
        val shouldRun = stopReason == null
        if (!shouldRun) {
            requested = false
            instanceFlow.value?.let {
                LogUtils.i("Companion disable requested: reason=$stopReason, appId=$appId")
                it.disableSelf()
                return@launchServiceControl
            }
        }
        if (!PermissionStates.writeSecureSettings.value) return@launchServiceControl
        val names = app.getSecureA11yServices()
        val changed = if (shouldRun) names.add(component) else names.remove(component)
        if (shouldRun) {
            val wasRequested = requested
            requested = true
            if (!wasRequested || changed) {
                LogUtils.i("Companion enable requested: appId=$appId, alreadyListed=${!changed}")
            }
        } else if (changed) {
            LogUtils.i("Companion disable requested: reason=$stopReason, appId=$appId")
        }
        if (changed) {
            if (shouldRun) app.putSecureInt(Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            app.putSecureA11yServices(names)
        }
    }
}
