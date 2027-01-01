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
import li.gkd.app.a11y.A11yCloseDecision
import li.gkd.app.a11y.a11ySentinelCountAfter
import li.gkd.app.a11y.a11ySentinelLastAtAfter
import li.gkd.app.a11y.decideA11yClose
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
import li.gkd.app.priv.currentUserId
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.priv.recoverPrivilegeContext
import li.gkd.app.priv.requestPrivilegeRecovery
import li.gkd.app.priv.uiAutomationFlow
import li.gkd.app.resources.*
import li.gkd.app.settings.AutomatorMode
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.settings.SettingsRepository.settings
import li.gkd.app.store.AppStore.updateEnableAutomator
import li.gkd.app.ui.app.showAccessRestrictedSettingsDialog
import li.gkd.app.ui.share.launchUi
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.componentName
import li.gkd.app.util.dump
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
        if (A11yService.isRunning.value || uiAutomationFlow.value != null) {
            markOwnA11yClose()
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

private const val A11Y_OWN_CLOSE_WINDOW = 3_000L

@Volatile private var lastOwnA11yCloseAt = 0L

/** switchAutomatorService 关闭路径打点，3 秒内的销毁算我们自己关的。 */
fun markOwnA11yClose() {
    lastOwnA11yCloseAt = System.currentTimeMillis()
}

private fun readEnabledA11yLastWriter(): String? {
    val service = checkNotNull(android.os.ServiceManager.getService("settings"))
    val now = System.currentTimeMillis()
    val records =
        service.dump { reader ->
            li.gkd.app.matching.diagnostics.parseAccessibilitySettingsDump(
                reader.lineSequence(),
                now,
                now,
                "a11y-destroyed",
            )
        }
    // Prefer this process's own user (multi-user / work profile),
    // then user 0, then whatever record came first.
    return li.gkd.app.matching.diagnostics
        .selectEnabledAccessibilityLastWriter(records, currentUserId)
}

private fun onA11yKilledBySystem(sourcePackage: String?) {
    LogUtils.i("onA11yKilledBySystem source=$sourcePackage")
    // 先验证再登记：特权上下文在不等于自动化能连上（受限、被占用、
    // 连接抛错都会失败）。真连上了才切工作模式并说已切换；
    // 没连上保持无障碍模式，不把用户晾在开不了的自动化模式里。
    var switched = false
    if (privilegeContextFlow.value != null) {
        AutomationService.tryConnect()
        switched = uiAutomationFlow.value != null
    }
    // The dialog still shows only once, but a later kill switches the
    // work mode again: that must never happen silently, so repeat
    // kills get a toast with the same wording.
    if (settings.value.a11yKilledNoticeShown) {
        ToastUtils.show(
            if (switched) {
                Res.string.a11y_killed_switched.getSync()
            } else {
                Res.string.a11y_killed_not_switched.getSync()
            },
            forced = true,
        )
    }
    val now = System.currentTimeMillis()
    SettingsRepository.updateSettings {
        it.copy(
            a11yExternalCloseCount = a11ySentinelCountAfter(
                A11yCloseDecision.KilledBySystem,
                it.a11yExternalCloseCount,
                it.a11yKilledBySystem,
            ),
            a11yExternalCloseLastAt = a11ySentinelLastAtAfter(
                A11yCloseDecision.KilledBySystem,
                now,
            ),
            a11yKilledBySystem = true,
            a11yKilledNoticePending = !it.a11yKilledNoticeShown,
            a11yKilledNoticeSwitched = switched,
            a11yKilledBySource = sourcePackage,
            automatorMode =
                if (switched) AutomatorMode.Automation.value else it.automatorMode,
            enableAutomator = switched,
        )
    }
    // 回读登记结果：说已切换就必须模式与开关都真落下去了。
    val after = settings.value
    if (switched &&
        (after.automatorMode != AutomatorMode.Automation.value ||
            !after.enableAutomator)
    ) {
        LogUtils.w(
            "onA11yKilledBySystem switch not persisted: " +
                "mode=${after.automatorMode} enableAutomator=${after.enableAutomator}",
        )
    }
    CompanionServiceController.update()
}

/** 用户自己关的：清哨兵计数与时间，不留着误判下一次正常开关。 */
private fun clearA11ySentinel() {
    val current = settings.value
    if (current.a11yExternalCloseCount == 0 &&
        current.a11yExternalCloseLastAt == 0L
    ) {
        return
    }
    SettingsRepository.updateSettings {
        it.copy(
            a11yExternalCloseCount = a11ySentinelCountAfter(
                A11yCloseDecision.UserClosed,
                it.a11yExternalCloseCount,
                it.a11yKilledBySystem,
            ),
            a11yExternalCloseLastAt = a11ySentinelLastAtAfter(
                A11yCloseDecision.UserClosed,
                System.currentTimeMillis(),
            ),
        )
    }
}

/**
 * 无障碍销毁且不是 replacement/temp 时，在 updateEnableAutomator(false) 之前判断：
 * 最近 3 秒内软件自己点过关闭，或最后写入者是系统设置/我们自己，按原逻辑处理；
 * 最后写入者是其他包（安全中心等），第一次就按被系统清空处理；
 * 读不到写入者（没有 DUMP 权限都会读不到）时，10 分钟内第二次才按被清，首次只记录：
 * 停止自动重开（fixA11yService 直接返回），自动化可用自动切换，提示只弹一次。
 * 不按具体包名写死，其他品牌的类似行为同样适用。
 */
fun onA11yDestroyedCheckExternal() {
    if (System.currentTimeMillis() - lastOwnA11yCloseAt <= A11Y_OWN_CLOSE_WINDOW) {
        clearA11ySentinel()
        ToastUtils.show(Res.string.a11y_stopped.getSync())
        updateEnableAutomator(false)
        return
    }
    appScope.launchLogged(Dispatchers.IO) {
        val source =
            try {
                readEnabledA11yLastWriter()
            } catch (e: Exception) {
                LogUtils.e("read settings dump failed", e)
                null
            }
        withContext(Dispatchers.Main) {
            // Reconnected while the dump was being read: this
            // destroy is already superseded, do not treat it as
            // the system closing the service.
            if (A11yService.isRunning.value) return@withContext
            val now = System.currentTimeMillis()
            when (
                decideA11yClose(
                    source,
                    app.packageName,
                    now,
                    settings.value.a11yExternalCloseLastAt,
                )
            ) {
                A11yCloseDecision.UserClosed -> {
                    // 用户在系统里自己关的，或我们自己写的名单，按原逻辑处理；
                    // 哨兵清零，不把下一次正常开关误判成被清。
                    clearA11ySentinel()
                    ToastUtils.show(Res.string.a11y_stopped.getSync())
                    updateEnableAutomator(false)
                }
                A11yCloseDecision.KilledBySystem -> onA11yKilledBySystem(source)
                A11yCloseDecision.UnknownFirst -> {
                    // 读不到写入者（没有 DUMP 权限都会读不到）且不是 10 分钟内第二次，
                    // 不当被清：只记一次外部关闭，按用户自己关处理。
                    SettingsRepository.updateSettings {
                        it.copy(
                            a11yExternalCloseCount = a11ySentinelCountAfter(
                                A11yCloseDecision.UnknownFirst,
                                it.a11yExternalCloseCount,
                                it.a11yKilledBySystem,
                            ),
                            a11yExternalCloseLastAt = a11ySentinelLastAtAfter(
                                A11yCloseDecision.UnknownFirst,
                                now,
                            ),
                        )
                    }
                    ToastUtils.show(Res.string.a11y_stopped.getSync())
                    updateEnableAutomator(false)
                }
            }
        }
    }
}

/** 无障碍成功连上并稳定存活后清掉被系统关闭状态，状态行不永远卡住。 */
fun onA11yStable() {
    if (!settings.value.a11yKilledBySystem && settings.value.a11yExternalCloseCount == 0) return
    SettingsRepository.updateSettings {
        it.copy(
            a11yExternalCloseCount = 0,
            a11yExternalCloseLastAt = 0L,
            a11yKilledBySystem = false,
            a11yKilledBySource = null,
        )
    }
}

private suspend fun fixA11yService() {
    // 已认定被系统反复关闭时不再自动重开，避免来回跳。
    if (settings.value.a11yKilledBySystem) return
    val component = effectiveA11yComponent()
    if (isA11yBound(component) || !PermissionStates.writeSecureSettings.updateAndGet()) return
    if (component in app.getSecureA11yServices()) {
        // A scoped resume may have submitted the component before its bind callback arrives.
        if (awaitA11yBinding(component) || !canContinueA11yRequest(component, automatic = true))
            return
    }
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
