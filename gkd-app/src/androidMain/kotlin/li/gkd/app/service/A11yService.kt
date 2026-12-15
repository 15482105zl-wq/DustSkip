package li.gkd.app.service

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.selecttospeak.SelectToSpeakService
import com.google.android.accessibility.selecttospeak.SelectToSpeakServicePrivileged
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import li.gkd.app.app
import li.gkd.app.appScope
import li.gkd.app.logging.LogUtils
import li.gkd.app.matching.AndroidAutomationSession
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.matching.AndroidMatchHost
import li.gkd.app.matching.MatchingRuntime
import li.gkd.app.matching.diagnostics.MatchServiceEvent
import li.gkd.app.matching.input.AndroidForegroundState
import li.gkd.app.matching.input.currentTopActivity
import li.gkd.app.matching.input.updateTopActivity
import li.gkd.app.permission.PermissionStates
import li.gkd.app.platform.lifecycle.LifecycleHooks
import li.gkd.app.platform.overlay.KeepAliveOverlayCoordinator
import li.gkd.app.priv.hasInputInjectionPermission
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.record.RuntimeRecordRepository
import li.gkd.app.resources.*
import li.gkd.app.settings.AutomatorMode
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.store.AppStore.updateEnableAutomator
import li.gkd.app.util.AndroidTarget
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.componentName

@SuppressLint("AccessibilityPolicy")
abstract class A11yService : AccessibilityService(), AndroidAutomationSession {
    private val lifecycleHooks = LifecycleHooks()
    override val scope = MainScope()
    override val mode
        get() = AutomatorMode.A11y

    override val windowNodeInfo: AccessibilityNodeInfo?
        get() = rootInActiveWindow

    override val windowInfos: List<AccessibilityWindowInfo>
        get() = windows

    override suspend fun screenshot(): Bitmap? = suspendCancellableCoroutine { cont ->
        if (AndroidTarget.R) {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                application.mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) {
                            cont.resume(null)
                        }
                    }

                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            if (cont.isActive) {
                                cont.resume(
                                    Bitmap.wrapHardwareBuffer(
                                        screenshot.hardwareBuffer,
                                        screenshot.colorSpace,
                                    ),
                                )
                            }
                        } finally {
                            screenshot.hardwareBuffer.close()
                        }
                    }
                },
            )
        } else {
            cont.resume(null)
        }
    }

    override val matchHost by lazy { AndroidMatchHost(this) }
    override val subscribedEventTypes: Int?
        get() = serviceInfo?.eventTypes

    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean = handleVolumeKeySilence(event)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!connected) return
        matchHost.onA11yEvent(event)
        runCatching { li.gkd.app.priv.PairingCodeReader.onEvent(this, scope, event) }
    }

    private var tempShutdownFlag = false
    @Volatile private var replacementRequested = false
    @Volatile private var intentionalShutdown = false
    @Volatile private var connectedAtMillis = 0L

    fun shutdownForReplacement() {
        if (replacementRequested) return
        replacementRequested = true
        LogUtils.i("a11y shutdown reason=replacement -> ${this::class.simpleName}")
        shutdown(true)
    }

    fun writeReplacement(write: () -> Boolean): Boolean {
        val previous = replacementRequested
        replacementRequested = true
        var written = false
        try {
            written = write()
            return written
        } finally {
            if (!written) replacementRequested = previous
        }
    }

    override fun shutdown(temp: Boolean) {
        intentionalShutdown = true
        LogUtils.i(
            "a11y shutdown reason=${if (temp) "temp" else "user"} -> ${this::class.simpleName}"
        )
        keepAliveOverlayJob?.cancel()
        if (temp) {
            tempShutdownFlag = true
            // 临时关闭置持久化标记，恢复时凭标记加回；换版关闭不算临时关闭。
            if (!replacementRequested) markScopedTempShutdown()
        }
        disableSelf()
    }

    private var destroyed = false
    private var connected = false

    val wm by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }

    init {
        lifecycleHooks.useLogLifecycle(this)
        lifecycleHooks.onCreated {
            scope.launch {
                delay(3000)
                if (!(destroyed || connected)) {
                    ToastUtils.show(Res.string.a11y_start_timeout.getSync(), forced = true)
                }
            }
        }
        lifecycleHooks.onDestroyed {
            destroyed = true
            scope.cancel()
            if (!connected) return@onDestroyed
            MatchingRuntime.coordinator.detach(this)
            val ownsState = instance === this
            if (ownsState) {
                instanceFlow.value = null
                isRunning.value = false
            }
            CompanionServiceController.update()
            KeepAliveOverlayCoordinator.releaseAccessibilityAfterHandoff(
                KeepAliveOverlayCoordinator.Source.Accessibility,
                this,
            )
            if (!replacementRequested) {
                if (tempShutdownFlag) {
                    ToastUtils.show(Res.string.a11y_partially_disabled.getSync())
                } else if (intentionalShutdown) {
                    ToastUtils.show(Res.string.a11y_stopped.getSync())
                    if (ownsState) {
                        updateEnableAutomator(false)
                        clearA11yRecoveryMarkers()
                    }
                } else if (ownsState) {
                    // 不是咱们关的：系统把刚绑上的服务摘了（vivo 受限设置回收
                    // 约 0.3 秒摘一次）。写日志、弹明确引导，保留开启意图，
                    // 有写安全设置权限时退避重挂，不跟系统对打成循环。
                    val livedMillis =
                        if (connectedAtMillis > 0) {
                            System.currentTimeMillis() - connectedAtMillis
                        } else {
                            -1L
                        }
                    LogUtils.i(
                        "onA11yRemovedBySystem -> ${this::class.simpleName}" +
                            " livedMillis=$livedMillis" +
                            " stillListed=${this::class.componentName in app.getSecureA11yServices()}" +
                            " intentional=$intentionalShutdown" +
                            " writeSecureSettings=${PermissionStates.writeSecureSettings.value}"
                    )
                    // 引导提示不在这里弹：onA11yRemovedBySystem 先试自动切
                    // 自动化，切成了只弹已切换提示，切不成再弹这条引导。
                    onA11yRemovedBySystem(this::class.componentName, livedMillis)
                }
            }
            val context = privilegeContextFlow.value
            val page = AndroidForegroundState.currentPage
            val cpn = context?.topCpn()
            AndroidForegroundState.withTopActivityLock {
                if (
                    cpn != null &&
                        context === privilegeContextFlow.value &&
                        page === AndroidForegroundState.currentPage &&
                        !currentTopActivity.sameAs(cpn.packageName, cpn.className)
                ) {
                    updateTopActivity(cpn.packageName, cpn.className)
                }
            }
            appScope.launch {
                try {
                    scope.coroutineContext[Job]?.join()
                    RuntimeRecordRepository.flush()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogUtils.e("Runtime record flush failed", e)
                }
            }
        }
    }

    private var keepAliveOverlayJob: Job? = null

    private fun attachKeepAliveOverlay() {
        keepAliveOverlayJob?.cancel()
        keepAliveOverlayJob = scope.launch {
            KeepAliveOverlayCoordinator.acquireAccessibility(
                KeepAliveOverlayCoordinator.Source.Accessibility,
                this@A11yService,
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        lifecycleHooks.dispatchCreated()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        LogUtils.i("onA11yConnected -> ${this::class.simpleName}")
        val useA11y = SettingsRepository.settings.value.useA11y
        // 没手动选过触摸优化时，普通版和特权版谁绑上认谁（老用户已在特权版的不动），
        // 不因首选计算把正在跑的服务自关；手动选过才按选择校验。
        val manualChoice = SettingsRepository.settings.value.enablePrivilegedA11y
        val preferred = preferredComponent
        // 只有首选组件确实能启用（有写安全设置权限或已在系统名单里）才允许
        // 自关换版；否则认系统绑上的那个，避免特权未连接时特权版绑上即自关、
        // 又没权限把普通版挂回去，跳广告直接停掉。
        val preferredCanEnable =
            PermissionStates.writeSecureSettings.updateAndGet() ||
                preferred in app.getSecureA11yServices()
        if (!useA11y ||
            (manualChoice != null &&
                this::class.componentName != preferred &&
                preferredCanEnable)
        ) {
            LogUtils.i(
                "onA11yConnected self-close -> ${this::class.simpleName}" +
                    " useA11y=$useA11y preferred=${preferred.flattenToShortString()}"
            )
            if (!useA11y) {
                ToastUtils.show(Res.string.a11y_automation_mode_notice.getSync(), forced = true)
            } else {
                ToastUtils.show(Res.string.a11y_replaced_notice.getSync(), forced = true)
            }
            shutdownForReplacement()
            scope.cancel()
            return
        }
        if (manualChoice != null && this::class.componentName != preferred) {
            LogUtils.i(
                "onA11yConnected accept bound -> ${this::class.simpleName}" +
                    " preferred=${preferred.flattenToShortString()} cannot enable yet"
            )
        }
        instance?.takeIf { it !== this }?.shutdownForReplacement()
        connected = true
        connectedAtMillis = System.currentTimeMillis()
        scope.launch {
            delay(60_000)
            if (connected && instance === this@A11yService) {
                resetA11yRehangAttempts("stable60s")
            }
        }
        instanceFlow.value = this
        isRunning.value = true
        // 绑定成功即恢复成功：清临时关闭/外部摘除标记与回前台修复计数，
        // 重挂计数清掉一半，稳定满 60 秒再全清零。
        clearA11yRecoveryMarkers()
        resetA11yFixAttempts()
        halveA11yRehangAttempts("bound")
        updateEnableAutomator(true)
        StatusService.autoStart()
        attachKeepAliveOverlay()
        ToastUtils.show(Res.string.a11y_started.getSync())
        AndroidAutomationSessions.onA11yConnected(this)
        CompanionServiceController.update()
    }

    override fun onDestroy() {
        lifecycleHooks.dispatchDestroyed()
        super.onDestroy()
        if (connected) {
            AndroidAutomationSessions.recordServiceEvent(this, MatchServiceEvent.Disconnected)
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        LogUtils.i(
            "onA11yUnbind -> ${this::class.simpleName}" +
                " stillListed=${this::class.componentName in app.getSecureA11yServices()}" +
                " intentional=$intentionalShutdown replacement=$replacementRequested" +
                " temp=$tempShutdownFlag" +
                " writeSecureSettings=${PermissionStates.writeSecureSettings.value}"
        )
        keepAliveOverlayJob?.cancel()
        return super.onUnbind(intent)
    }

    companion object {
        val standardComponent by lazy { SelectToSpeakService::class.componentName }
        val privilegedComponent by lazy { SelectToSpeakServicePrivileged::class.componentName }
        val preferredComponent
            get() =
                when (SettingsRepository.settings.value.enablePrivilegedA11y) {
                    // 手动关触摸优化：固定普通版，特权通断都不翻。
                    false -> standardComponent
                    // 手动开触摸优化：特权连上才用特权版；没连上先用正在跑的
                    // 或普通版保跳广告可用，特权恢复后再交接。
                    true ->
                        if (privilegeContextFlow.value != null &&
                            hasInputInjectionPermission()
                        )
                            privilegedComponent
                        else instance?.let { it::class.componentName } ?: standardComponent
                    // 没手动选过：谁在跑就认谁，不因特权连接恢复自动翻转，
                    // 避免交接重启打断底部手势、首选不匹配静默自关。
                    null -> instance?.let { it::class.componentName } ?: standardComponent
                }

        val isRunning: StateFlow<Boolean>
            field = MutableStateFlow(false)

        val instanceFlow: StateFlow<A11yService?>
            field = MutableStateFlow(null)

        val instance: A11yService?
            get() = instanceFlow.value
    }
}
