package li.gkd.app.service

import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.lifecycleScope
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import li.gkd.app.META
import li.gkd.app.a11y.useA11yServiceEnabledFlow
import li.gkd.app.logging.LogUtils
import li.gkd.app.app
import li.gkd.app.app.AppInfoRepository
import li.gkd.app.data.subscription.SubscriptionState
import li.gkd.app.matching.input.topTaskAppId
import li.gkd.app.matching.input.topTaskAppIdFlow
import li.gkd.app.notif.ForegroundNotificationKey
import li.gkd.app.notif.NotificationCatalog
import li.gkd.app.notif.replaceNotificationTemplate
import li.gkd.app.permission.PermissionStates
import li.gkd.app.priv.PrivilegeServiceStatus
import li.gkd.app.priv.privilegeServiceStatusFlow
import li.gkd.app.priv.uiAutomationFlow
import li.gkd.app.resources.*
import li.gkd.app.rule.RuleSummary
import li.gkd.app.settings.AppLanguage
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.settings.SettingsRepository.actionCount
import li.gkd.app.settings.SettingsRepository.settings
import li.gkd.app.util.IntentUtils
import org.jetbrains.compose.resources.getString

class StatusService : LifecycleHookService() {

    private val a11yServiceEnabledFlow by lazy { useA11yServiceEnabledFlow(lifecycleScope) }

    private suspend fun statusTriple(): Triple<String, String, String?> {
        val abRunning = A11yService.isRunning.value
        val automationRunning = uiAutomationFlow.value != null
        val store = settings.value
        val appId = topTaskAppId
        // 与临时关闭判定共用同一口径：本应用、系统设置、桌面永不算被屏蔽。
        val partiallyDisabled = store.enableAutomator && currentAppBlocked
        val ruleSummary = SubscriptionState.ruleSummaryFlow.value
        val count = actionCount.value
        val privilegeServiceStatus = privilegeServiceStatusFlow.value
        val title =
            if (store.useCustomNotifText) {
                store.customNotifTitle.replaceNotificationTemplate(ruleSummary, count)
            } else {
                META.appName
            }
        return if (PermissionStates.appOpsRestrictedFlow.value) {
            Triple(title, getString(Res.string.permission_restricted_reauthorize), "gkd://page/4")
        } else if (privilegeServiceStatus == PrivilegeServiceStatus.DisconnectedDesired) {
            Triple(title, getString(Res.string.privilege_service_connection_lost), "gkd://page/4")
        } else if (!automationRunning && !abRunning) {
            val text =
                when {
                    store.useA11y && a11yServiceEnabledFlow.value ->
                        getString(Res.string.a11y_fault)
                    store.useA11y && !PermissionStates.writeSecureSettings.updateAndGet() ->
                        getString(Res.string.a11y_unauthorized)
                    partiallyDisabled -> {
                        val name = AppInfoRepository.snapshot?.apps?.get(appId)?.name ?: appId
                        getString(Res.string.service_partially_disabled_detail, name)
                    }
                    store.enableAutomator ->
                        getString(
                            if (store.useA11y) Res.string.a11y_not_running
                            else Res.string.automation_not_running,
                        )
                    store.useA11y -> getString(Res.string.a11y_stopped)
                    else -> getString(Res.string.automation_stopped)
                }
            Triple(title, text, null)
        } else if (!store.enableMatch) {
            Triple(title, getString(Res.string.rule_matching_pause), "gkd://page?tab=1")
        } else if (store.useCustomNotifSubtitle) {
            Triple(
                title,
                store.customNotifText.replaceNotificationTemplate(ruleSummary, count),
                null,
            )
        } else {
            Triple(title, RuleSummary.statusText(ruleSummary, count), null)
        }
    }

    init {
        useServicePresence(
            stateFlow = isRunning,
            name = Res.string.persistent_notification,
            showStartToast = !app.justStarted,
        )
        onCreated {
            val foregroundStarted = NotificationCatalog.status().startForeground()
            LogUtils.i("StatusService onCreated startForeground=$foregroundStarted")
            if (!foregroundStarted) return@onCreated
            lifecycleScope.launch {
                combine(
                        A11yService.isRunning,
                        uiAutomationFlow,
                        settings,
                        SubscriptionState.ruleSummaryFlow,
                        privilegeServiceStatusFlow,
                        a11yServiceEnabledFlow,
                        PermissionStates.writeSecureSettings.grantedFlow,
                        PermissionStates.appOpsRestrictedFlow,
                        topTaskAppIdFlow,
                        actionCount.debounce(1000L.milliseconds),
                        AppLanguage.locale,
                    ) {
                        statusTriple()
                    }
                    .collect {
                        NotificationCatalog.status(
                                title = it.first,
                                text = it.second,
                                uri = it.third,
                            )
                            .startForeground()
                    }
            }
        }
    }

    companion object {
        val isRunning: StateFlow<Boolean>
            field = MutableStateFlow(false)

        // 前台服务本身不需要通知权限：通知被拒只是通知栏不显示，
        // 保活照样要启动，不能拿通知权限当启动门槛。specialUse 也不在这里
        // 重复拦截，NotificationDispatcher 在服务内兜底（打日志并 stopSelf）。
        val needRestart
            get() = settings.value.enableStatusService && !isRunning.value

        fun start(): Boolean = IntentUtils.startForegroundService(StatusService::class)

        fun stop() = IntentUtils.stopService(StatusService::class)

        private var lastAutoStart = 0L

        fun autoStart() {
            LogUtils.i(
                "StatusService.autoStart enable=${settings.value.enableStatusService}" +
                    " isRunning=${isRunning.value}" +
                    " notification=${PermissionStates.notification.updateAndGet()}" +
                    " specialUseAppOpMode=${PermissionStates.foregroundServiceSpecialUseMode()}"
            )
            if (System.currentTimeMillis() - lastAutoStart < 1000) return
            // 重启自动打开通知栏状态服务
            // 需要前台、已有服务或开机广播等系统豁免场景，否则系统可能拒绝启动前台服务
            if (needRestart) {
                // 只在真的发出启动请求时置位节流时间：发出失败不吃节流，
                // 下一次回前台/绑定成功还能立刻重试。
                if (start()) {
                    lastAutoStart = System.currentTimeMillis()
                }
            } else if (!isRunning.value) {
                // 常驻通知由旧版本进程发出后, 服务不再运行时它会一直留在通知栏并保持
                // 首次渲染时的旧图标, 而此前没有任何代码清理它; 服务不在运行且不需要
                // 重启时直接取消, 不留过期通知. needRestart 为假时本函数不会启动服务,
                // 设置切换/特权连接等直接启动路径在启动时都会重新发布通知, 所以取消旧
                // 通知是自愈的; 服务运行中时不碰它, 避免干扰前台服务自己的通知.
                NotificationManagerCompat.from(app).cancel(ForegroundNotificationKey.Status.id)
            }
        }
    }
}
