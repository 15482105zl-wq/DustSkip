package li.gkd.app.service

import android.content.ComponentName
import android.content.Intent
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
        // 用户手动点开关，清零自动重挂计数与恢复标记，手动决定优先。
        resetA11yRehangAttempts("manualSwitch")
        resetA11yFixAttempts()
        clearA11yRecoveryMarkers()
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
        val current = settings.value
        if (!current.scopedTempShutdown && !current.a11yExternallyRemoved) {
            // 组件不在名单且没有临时关闭/外部摘除标记：视为用户手动关闭，
            // 自动路径不加回去，开关状态跟系统对齐。
            LogUtils.i(
                "fixA11yService component not listed, mark disabled -> " +
                    component.flattenToShortString()
            )
            updateEnableAutomator(false)
            return
        }
        // 咱们临时关的或被系统摘掉的：开启意图还在，回前台直接加回去，
        // 不清 enableAutomator。标记等绑定成功后在 onServiceConnected 清。
        LogUtils.i(
            "fixA11yService recover not listed scopedTemp=${current.scopedTempShutdown}" +
                " externallyRemoved=${current.a11yExternallyRemoved} -> " +
                component.flattenToShortString()
        )
        if (!canContinueA11yRequest(component, automatic = true)) return
        if (!consumeA11yFixAttempt()) return
        if (!enableA11yService(component, restartIfEnabled = false, automatic = true)) return
        if (!awaitA11yBinding(component) && canContinueA11yRequest(component, automatic = true)) {
            ToastUtils.show(Res.string.a11y_restart_failed.getSync())
            showAccessRestrictedSettingsDialog()
        }
        return
    }
    // A scoped resume may have submitted the component before its bind callback arrives.
    if (awaitA11yBinding(component) || !canContinueA11yRequest(component, automatic = true))
        return
    // 回前台/状态同步的修复单独计数，不吃系统摘除的重挂额度；
    // 进程内最多修 3 次，绑定成功或手动开关清零，避免死循环重挂。
    if (!consumeA11yFixAttempt()) return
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
                    if (current.scopedTempShutdown || current.a11yExternallyRemoved) {
                        // 临时关闭或被系统摘掉后不在名单：走恢复加回，
                        // 不清开启意图。
                        LogUtils.i("privilege switch recover, no component listed")
                        enableA11yService(component, restartIfEnabled = false)
                        CompanionServiceController.update()
                        return@launchServiceControl
                    }
                    // 两个组件都不在名单且无恢复标记：已被手动关闭，自动路径不加回去。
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

private val homeAppId: String? by lazy {
    app.resolveAppId(Intent.ACTION_MAIN, Intent.CATEGORY_HOME)
}

/**
 * 本应用、系统设置、桌面永不触发临时关闭：默认屏蔽名单（跟随匹配时）
 * 本来就含这三者，耦合进来会把无障碍在设置/桌面/本应用里关掉。
 */
private fun isNeverScopedApp(appId: String?): Boolean =
    appId == app.packageName || appId == "com.android.settings" || appId == homeAppId

val currentAppBlocked
    get() =
        settings.value.enableBlockA11yAppList &&
            !isNeverScopedApp(topTaskAppId) &&
            topTaskAppId in SettingsRepository.actualBlockA11yAppList

/** 分应用临时关闭无障碍时置位，恢复绑定成功时清位。 */
fun markScopedTempShutdown() {
    if (!settings.value.scopedTempShutdown) {
        SettingsRepository.updateSettings { it.copy(scopedTempShutdown = true) }
    }
}

/** 无障碍被系统外部摘掉时置位，开启意图保留，恢复绑定成功时清位。 */
fun markA11yExternallyRemoved() {
    if (!settings.value.a11yExternallyRemoved) {
        SettingsRepository.updateSettings { it.copy(a11yExternallyRemoved = true) }
    }
}

fun clearA11yRecoveryMarkers() {
    val current = settings.value
    if (current.scopedTempShutdown || current.a11yExternallyRemoved) {
        SettingsRepository.updateSettings {
            it.copy(scopedTempShutdown = false, a11yExternallyRemoved = false)
        }
    }
}

/** 回前台修复的单独计数：不吃系统摘除重挂额度，绑定成功或手动开关清零。 */
private var a11yFixAttempts = 0

fun resetA11yFixAttempts() {
    a11yFixAttempts = 0
}

private fun consumeA11yFixAttempt(): Boolean {
    if (a11yFixAttempts >= 3) {
        LogUtils.i("a11y fix exhausted attempts=$a11yFixAttempts")
        return false
    }
    a11yFixAttempts += 1
    LogUtils.i("a11y fix attempt=$a11yFixAttempts")
    return true
}

private fun updateScopedService(
    disabled: Boolean,
    @CallSite loc: String = "",
) =
    launchServiceControl(loc = loc) {
        if (!settings.value.enableAutomator || disabled != currentAppBlocked) {
            return@launchServiceControl
        }
        if (disabled) {
            markScopedTempShutdown()
            A11yService.instance?.shutdown(true)
            uiAutomationFlow.value?.shutdown(true)
            return@launchServiceControl
        }
        if (settings.value.useA11y) {
            // 恢复路径现查权限，不用缓存值，授权刚给上就能恢复。
            if (!PermissionStates.writeSecureSettings.updateAndGet()) {
                return@launchServiceControl
            }
            val component = effectiveA11yComponent()
            if (isA11yBound(component)) {
                clearA11yRecoveryMarkers()
                return@launchServiceControl
            }
            val current = settings.value
            if (component !in app.getSecureA11yServices() &&
                !current.scopedTempShutdown &&
                !current.a11yExternallyRemoved
            ) {
                // 不在名单又没有恢复标记：手动关闭的，不自动加回去。
                LogUtils.i("updateScopedService skip recover, not listed and no marker")
                return@launchServiceControl
            }
            // 标记等绑定成功后在 onServiceConnected 清，写名单成功不算恢复成功。
            enableA11yService(component, restartIfEnabled = false)
        } else {
            AutomationService.tryConnect(true)
            if (settings.value.scopedTempShutdown) {
                SettingsRepository.updateSettings { it.copy(scopedTempShutdown = false) }
            }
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

/** 延迟重挂因屏蔽/已恢复等原因放弃时退还次数，没真重挂不吃额度。 */
private fun refundA11yRehangAttempt(reason: String) {
    val attempts = settings.value.a11yRehangAttempts
    if (attempts > 0) {
        SettingsRepository.updateSettings { it.copy(a11yRehangAttempts = attempts - 1) }
        LogUtils.i("a11y rehang refund reason=$reason attempts=${attempts - 1}")
    }
}

/**
 * 无障碍被系统外部摘掉后的自愈：仅有写安全设置权限时重挂，
 * 延迟 2 秒、10 秒、60 秒，最多 3 次；用户关闭、屏蔽名单应用内、
 * 最近任务界面时不重挂。没权限只弹引导（调用处已弹），不重试。
 */
private var pendingA11yRehang: Job? = null

fun onA11yRemovedBySystem(component: ComponentName, livedMillis: Long) {
    // 外部摘除不清开启意图：先置恢复标记，回前台靠 fix 加回，
    // 不再出现被摘置 false、回本应用系统重绑又置 true 的循环。
    markA11yExternallyRemoved()
    if (!PermissionStates.writeSecureSettings.updateAndGet()) {
        // 没权限加不回去：保留意图和标记，只走引导；
        // 回前台时常驻保活先拉起，用户授权后 fix 即可恢复。
        LogUtils.i(
            "onA11yRemovedBySystem no writeSecureSettings, keep intent listed=" +
                (component in app.getSecureA11yServices())
        )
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
            refundA11yRehangAttempt("abandoned blockedOrDisabled")
            return@launch
        }
        if (isA11yBound(component) ||
            !PermissionStates.writeSecureSettings.updateAndGet()
        ) {
            refundA11yRehangAttempt("abandoned boundOrNoPermission")
            return@launch
        }
        // 等待期间被移出名单也照样加回：外部摘除标记在，意图保留，
        // enableA11yService 对不在名单的组件直接添加、在名单的先移除再添加。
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
