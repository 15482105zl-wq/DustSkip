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
import li.gkd.app.settings.AppScopePolicy
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.util.componentName

object CompanionServiceController {
    private val component by lazy { SelectToSpeakServiceCompanion::class.componentName }

    @Volatile private var requested = false
    private var overlayJob: Job? = null

    val instanceFlow: StateFlow<SelectToSpeakServiceCompanion?>
        field = MutableStateFlow(null)

    /** 配套服务在不在系统已启用的无障碍服务列表里（特权从未连上过时就不在）。 */
    fun isListed(): Boolean = component in app.getSecureA11yServices()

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
        // 配套服务是否启用只看模式、开关和屏蔽名单，不看特权会话在不在：
        // 音量键拦截不依赖会话；会话还没连上只是暂时的（开机、应用更新、
        // 特权重连的空档），不能因此把配套服务关掉，否则每次都得等重连
        // 才加回来，空档里音量键就拦不到。应用启动时 fixRestartAutomatorService
        // 就会调 update()，自动化模式在跑就直接把配套服务加回来，不等重连。
        // 例外：无障碍模式进了屏蔽名单 App，主服务会被整个关掉，两个按键
        // 接收方同时没了、音量键静音失效；这时把配套服务顶上来，只接音量键。
        val blockedInA11yMode =
            !settings.useAutomation && settings.enableAutomator && currentAppBlocked
        val stopReason =
            when {
                !settings.useAutomation && !blockedInA11yMode -> "not_automation_mode"
                !settings.enableAutomator -> "automator_disabled"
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
        // 权限状态现查现取，不读缓存的旧值：特权刚连上时缓存还是旧的，
        // 读旧值会直接 return、配套服务加不回来。
        if (!PermissionStates.writeSecureSettings.updateAndGet()) return@launchServiceControl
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
