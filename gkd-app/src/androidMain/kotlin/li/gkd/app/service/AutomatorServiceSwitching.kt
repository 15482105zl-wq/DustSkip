package li.gkd.app.service

import android.content.ComponentName
import android.provider.Settings
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import li.gkd.app.app
import li.gkd.app.appScope
import li.gkd.app.error.BusinessError
import li.gkd.app.logging.LogUtils
import li.gkd.app.error.ErrorMessage
import li.gkd.app.matching.input.ForegroundIdentity
import li.gkd.app.matching.input.systemRecentCn
import li.gkd.app.matching.input.topTaskAppId
import li.gkd.app.permission.PermissionStates
import li.gkd.app.priv.AutomationService
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.priv.recoverPrivilegeContext
import li.gkd.app.priv.requestPrivilegeRecovery
import li.gkd.app.priv.uiAutomationFlow
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.settings.SettingsRepository.settings
import li.gkd.app.store.AppStore.updateEnableAutomator
import li.gkd.app.ui.app.showAccessRestrictedSettingsDialog
import li.gkd.app.ui.share.launchUi
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.componentName
import li.gkd.app.util.launchLogged
import li.songe.codeorigin.CallSite

private const val A11Y_AWAIT_START_TIME = 2000L
private const val A11Y_AWAIT_FIX_TIME = 1000L

/**
 * 没手动选过触摸优化时，系统名单里已经挂着哪个就用哪个（老用户已在特权版的不翻），
 * 名单里都没有才用首选（普通版或正在跑的）。
 */
private fun effectiveA11yComponent(): ComponentName {
    if (settings.value.enablePrivilegedA11y != null) return A11yService.preferredComponent
    val listed = app.getSecureA11yServices()
    return when {
        A11yService.privilegedComponent in listed -> A11yService.privilegedComponent
        A11yService.standardComponent in listed -> A11yService.standardComponent
        else -> A11yService.preferredComponent
    }
}

private fun isA11yBound(component: ComponentName): Boolean =
    A11yService.instance?.let { it::class.componentName } == component

private suspend fun awaitA11yBinding(component: ComponentName): Boolean =
    withTimeoutOrNull(A11Y_AWAIT_START_TIME.milliseconds) {
        A11yService.instanceFlow.first { service ->
            service?.let { it::class.componentName } == component
        }
    } != null

private fun canContinueA11yRequest(component: ComponentName, automatic: Boolean): Boolean {
    val current = settings.value
    return current.useA11y &&
        (!automatic || (current.enableAutomator && !currentAppBlocked)) &&
        component == effectiveA11yComponent()
}

private class A11ySettingsWriteFailure(operation: String, cause: SecurityException? = null) :
    IllegalStateException("Accessibility settings write failed: $operation", cause), BusinessError {
    override val errorCode = "a11y_settings_write_failed"
    override val errorMessage = ErrorMessage.Resource(Res.string.a11y_enable_failed)
}

private inline fun writeA11ySetting(operation: String, write: () -> Boolean) {
    val written =
        try {
            write()
        } catch (error: SecurityException) {
            throw A11ySettingsWriteFailure(operation, error)
        }
    if (!written) throw A11ySettingsWriteFailure(operation)
}

private suspend fun enableA11yService(
    component: ComponentName,
    restartIfEnabled: Boolean,
    automatic: Boolean = false,
): Boolean {
    var names = app.getSecureA11yServices()
    val previousComponent =
        if (component == A11yService.standardComponent) A11yService.privilegedComponent
        else A11yService.standardComponent
    writeA11ySetting("enable ACCESSIBILITY_ENABLED") {
        app.putSecureInt(Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }
    val previousService = A11yService.instance
    fun submit(operation: String) {
        val write = { app.putSecureA11yServices(names) }
        writeA11ySetting(operation) {
            previousService?.writeReplacement(write) ?: write()
        }
    }
    names.remove(previousComponent)
    val restart = restartIfEnabled && names.contains(component)
    if (restart) {
        // 无障碍出现故障，先移除再添加以触发系统重启服务。
        names.remove(component)
        submit("remove ${component.flattenToShortString()} before restart")
        // 必须等待一段时间，否则概率不会触发系统重启无障碍。
        delay(A11Y_AWAIT_FIX_TIME.milliseconds)
        if (!canContinueA11yRequest(component, automatic)) return false
        names = app.getSecureA11yServices()
        names.remove(previousComponent)
    }
    names.add(component)
    val action = if (restart) "restore after removal" else "enable"
    submit("$action ${component.flattenToShortString()}")
    return true
}

private suspend fun startA11yService() {
    if (!PermissionStates.writeSecureSettings.updateAndGet()) {
        ToastUtils.show(Res.string.secure_settings_permission_required.getSync())
        return
    }
    val component = effectiveA11yComponent()
    if (isA11yBound(component) || !enableA11yService(component, restartIfEnabled = true)) return
    // https://github.com/orgs/gkd-kit/discussions/799
    if (!awaitA11yBinding(component) && canContinueA11yRequest(component, automatic = false)) {
        ToastUtils.show(Res.string.a11y_enable_failed.getSync())
        showAccessRestrictedSettingsDialog()
    }
}

fun switchAutomatorService(@CallSite loc: String = "") =
    launchServiceControl(loc = loc) {
        // 用户手动点开关，清零自动重挂计数。
        resetA11yRehangAttempts("manualSwitch")
        if (A11yService.isRunning.value || uiAutomationFlow.value != null) {
            updateEnableAutomator(false)
            A11yService.instance?.shutdown()
            uiAutomationFlow.value?.shutdown()
        } else if (settings.value.useA11y) {
            requestPrivilegeRecovery()
            startA11yService()
        } else if (privilegeContextFlow.value == null) {
            appScope.launchLogged(Dispatchers.IO) {
                recoverPrivilegeContext()
                withServiceControl {
                    if (!settings.value.useA11y) AutomationService.tryConnect()
                }
            }
        } else {
            AutomationService.tryConnect()
        }
        CompanionServiceController.update()
    }

private suspend fun fixA11yService() {
    val component = effectiveA11yComponent()
    if (isA11yBound(component) || !PermissionStates.writeSecureSettings.updateAndGet()) return
    // 延迟重挂已排队时不插队，避免同一轮摘除消耗两次次数。
    if (pendingA11yRehang?.isActive == true) {
        LogUtils.i("fixA11yService skip, rehang already pending")
        return
    }
    if (component !in app.getSecureA11yServices()) {
        // 组件已不在系统名单：视为被关闭，任何自动路径都不能加回去，
        // 只能用户手动开。开关状态跟系统对齐。
        LogUtils.i(
            "fixA11yService component not listed, mark disabled -> " +
                component.flattenToShortString()
        )
        updateEnableAutomator(false)
        return
    }
    // A scoped resume may have submitted the component before its bind callback arrives.
    if (awaitA11yBinding(component) || !canContinueA11yRequest(component, automatic = true))
        return
    // 开机、状态同步、磁贴的修复也走同一个限次，避免被系统反复摘时死循环重挂。
    if (!consumeA11yRehangAttempt("fixRestart")) return
    if (!enableA11yService(component, restartIfEnabled = true, automatic = true)) return
    if (!awaitA11yBinding(component) && canContinueA11yRequest(component, automatic = true)) {
        ToastUtils.show(Res.string.a11y_restart_failed.getSync())
        showAccessRestrictedSettingsDialog()
    }
}

private fun fixAutomationService() {
    if (uiAutomationFlow.value == null && privilegeContextFlow.value != null) {
        AutomationService.tryConnect(true)
    }
}

fun fixRestartAutomatorService(@CallSite loc: String = "") =
    launchServiceControl(loc = loc) {
        if (settings.value.enableAutomator && !currentAppBlocked) {
            requestPrivilegeRecovery()
            if (settings.value.useA11y) {
                fixA11yService()
            } else {
                fixAutomationService()
            }
        }
        CompanionServiceController.update()
    }

private const val PRIVILEGE_SWITCH_DEBOUNCE_TIME = 3000L

private var pendingPrivilegeSwitch: Job? = null

fun switchA11yServiceForPrivilegeChange(@CallSite loc: String = "") {
    // 特权连接反复断连时不反复改写无障碍名单：等状态稳定再交接，
    // 最近任务界面（底部上滑手势期间）不切换服务，避免手势被打断弹回。
    pendingPrivilegeSwitch?.cancel()
    pendingPrivilegeSwitch =
        appScope.launch(Dispatchers.Main) {
            delay(PRIVILEGE_SWITCH_DEBOUNCE_TIME.milliseconds)
            while (topTaskAppId == systemRecentCn.packageName) {
                delay(PRIVILEGE_SWITCH_DEBOUNCE_TIME.milliseconds)
            }
            launchServiceControl(loc = loc) {
                val current = settings.value
                if (!current.enableAutomator || !current.useA11y || currentAppBlocked)
                    return@launchServiceControl
                val component = effectiveA11yComponent()
                if (isA11yBound(component) ||
                    !PermissionStates.writeSecureSettings.updateAndGet()
                ) {
                    return@launchServiceControl
                }
                val listed = app.getSecureA11yServices()
                if (A11yService.standardComponent !in listed &&
                    A11yService.privilegedComponent !in listed
                ) {
                    // 两个组件都不在名单：已被关闭，自动路径不加回去。
                    LogUtils.i("privilege switch skip, no component listed, mark disabled")
                    updateEnableAutomator(false)
                    return@launchServiceControl
                }
                LogUtils.i(
                    "switchA11yServiceForPrivilegeChange -> " +
                        component.flattenToShortString()
                )
                ToastUtils.show(Res.string.a11y_switching_notice.getSync())
                enableA11yService(component, restartIfEnabled = false)
                CompanionServiceController.update()
            }
        }
}

val currentAppBlocked
    get() =
        settings.value.enableBlockA11yAppList &&
            topTaskAppId in SettingsRepository.actualBlockA11yAppList

private fun updateScopedService(
    disabled: Boolean,
    @CallSite loc: String = "",
) =
    launchServiceControl(loc = loc) {
        if (!settings.value.enableAutomator || disabled != currentAppBlocked) {
            return@launchServiceControl
        }
        if (disabled) {
            A11yService.instance?.shutdown(true)
            uiAutomationFlow.value?.shutdown(true)
            return@launchServiceControl
        }
        if (settings.value.useA11y) {
            if (!PermissionStates.writeSecureSettings.value) {
                return@launchServiceControl
            }
            val component = effectiveA11yComponent()
            if (!isA11yBound(component)) enableA11yService(component, restartIfEnabled = false)
        } else {
            AutomationService.tryConnect(true)
        }
    }

private const val SERVICE_SCOPE_AWAIT_TIME = 3000L

private var pendingScopeChange: Job? = null

fun onTopTaskAppChanged(task: ForegroundIdentity) {
    appScope.launch(Dispatchers.Main) {
        pendingScopeChange?.cancel()
        CompanionServiceController.update()
        val blocked = currentAppBlocked
        pendingScopeChange = launchUi {
            // 只在最近任务界面延迟恢复带手势能力的无障碍。
            val delayResume =
                !blocked &&
                    task.appId == systemRecentCn.packageName &&
                    task.activityId == systemRecentCn.className &&
                    settings.value.useA11y &&
                    withContext(Dispatchers.IO) {
                        effectiveA11yComponent() == A11yService.standardComponent
                    }
            if (!blocked && !delayResume) {
                updateScopedService(false)
            }
            delay(SERVICE_SCOPE_AWAIT_TIME.milliseconds)
            if (currentAppBlocked) {
                updateScopedService(true)
            } else if (delayResume) {
                updateScopedService(false)
            }
        }
    }
}



fun resetA11yRehangAttempts(reason: String) {
    if (settings.value.a11yRehangAttempts != 0 ||
        settings.value.a11yRehangExhaustedNotified
    ) {
        LogUtils.i("a11y rehang attempts reset reason=$reason")
        SettingsRepository.updateSettings {
            it.copy(a11yRehangAttempts = 0, a11yRehangExhaustedNotified = false)
        }
    }
}

/** 持久化限次：最多 3 次，进程重启不清零；稳定绑定满 60 秒或手动开关才清零。 */
private fun consumeA11yRehangAttempt(reason: String): Boolean {
    val attempts = settings.value.a11yRehangAttempts
    if (attempts >= 3) {
        LogUtils.i("a11y rehang exhausted reason=$reason attempts=$attempts")
        if (!settings.value.a11yRehangExhaustedNotified) {
            SettingsRepository.updateSettings { it.copy(a11yRehangExhaustedNotified = true) }
            ToastUtils.show(Res.string.a11y_removed_by_system.getSync(), forced = true)
        }
        return false
    }
    SettingsRepository.updateSettings { it.copy(a11yRehangAttempts = attempts + 1) }
    LogUtils.i("a11y rehang attempt=${attempts + 1} reason=$reason")
    return true
}

/**
 * 无障碍被系统外部摘掉后的自愈：仅有写安全设置权限时重挂，
 * 延迟 2 秒、10 秒、60 秒，最多 3 次；用户关闭、屏蔽名单应用内、
 * 最近任务界面时不重挂。没权限只弹引导（调用处已弹），不重试。
 */
private var pendingA11yRehang: Job? = null

fun onA11yRemovedBySystem(component: ComponentName, livedMillis: Long) {
    if (component !in app.getSecureA11yServices()) {
        // 组件已不在名单：被用户或系统移除，视为关闭，不自动加回去。
        LogUtils.i(
            "onA11yRemovedBySystem component not listed, mark disabled -> " +
                component.flattenToShortString()
        )
        updateEnableAutomator(false)
        return
    }
    if (!PermissionStates.writeSecureSettings.updateAndGet()) {
        LogUtils.i("onA11yRemovedBySystem no writeSecureSettings, guide only")
        return
    }
    val attempt = settings.value.a11yRehangAttempts + 1
    if (!consumeA11yRehangAttempt("removedBySystem livedMillis=$livedMillis")) return
    val backoffMillis = when (attempt) {
        1 -> 2_000L
        2 -> 10_000L
        else -> 60_000L
    }
    pendingA11yRehang?.cancel()
    pendingA11yRehang = appScope.launch(Dispatchers.Main) {
        delay(backoffMillis.milliseconds)
        while (topTaskAppId == systemRecentCn.packageName) {
            delay(2_000.milliseconds)
        }
        val current = settings.value
        if (!current.enableAutomator || !current.useA11y || currentAppBlocked) {
            return@launch
        }
        if (isA11yBound(component) ||
            !PermissionStates.writeSecureSettings.updateAndGet()
        ) {
            return@launch
        }
        if (component !in app.getSecureA11yServices()) {
            // 等待期间被移出名单：视为关闭，不加回去。
            LogUtils.i("onA11yRemovedBySystem no longer listed, mark disabled")
            updateEnableAutomator(false)
            return@launch
        }
        LogUtils.i(
            "onA11yRemovedBySystem rehang attempt=$attempt -> " +
                component.flattenToShortString()
        )
        launchServiceControl {
            // 仍在名单里被系统解绑：先移除再添加才触发系统重绑，
            // 写回原名单等于没操作。
            if (!isA11yBound(component)) {
                enableA11yService(component, restartIfEnabled = true, automatic = true)
            }
        }
    }
}
