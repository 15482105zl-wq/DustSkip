package li.gkd.app.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.app.NotificationManagerCompat
import com.dustan.skipread.speak.LegacyImport
import com.dustan.skipread.speak.NotificationSwitch
import com.dustan.skipread.speak.Prefs
import com.dustan.skipread.speak.SpeakEngine
import com.dustan.skipread.speak.SpeakService
import com.dustan.skipread.speak.SpeakState
import com.dustan.skipread.island.IslandController
import com.dustan.skipread.island.IslandLogic
import com.dustan.skipread.island.IslandPrefs
import li.gkd.app.app
import li.gkd.app.appScope
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.androidState
import li.gkd.app.logging.LogUtils
import li.gkd.app.permission.PermissionStates
import li.gkd.app.platform.PlatformResult
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.resources.*
import li.gkd.app.service.switchAutomatorService
import li.gkd.app.util.AndroidTarget
import li.gkd.app.util.IntentUtils
import li.gkd.app.util.ToastUtils

@Composable
actual fun privilegeAvailable() = privilegeContextFlow.collectAsStateWithLifecycle().value != null

@Composable
actual fun ignoresBatteryOptimizations() =
    PermissionStates.ignoreBatteryOptimizations.checks.collectAsStateWithLifecycle().value?.granted


/** Component-level listener grant: after the 1.5.0 listener swap the
 *  system list can still hold the old component, so a package-level
 *  check passes while SpeakService itself was never enabled. */
private fun speakListenerGranted(): Boolean = try {
    val enabled = android.provider.Settings.Secure.getString(
        app.contentResolver,
        "enabled_notification_listeners",
    ) ?: return false
    val component = android.content.ComponentName(app, SpeakService::class.java)
    enabled.split(':').any {
        android.content.ComponentName.unflattenFromString(it) == component
    }
} catch (e: Exception) {
    false
}

/** Notification-listener access, kept in a flow so it refreshes with [RefreshPermissions]. */
private object NotificationListenerState {
    private val mutableFlow = MutableStateFlow(check())
    val flow: StateFlow<Boolean> = mutableFlow

    fun refresh() {
        mutableFlow.value = check()
    }

    private fun check(): Boolean =
        speakListenerGranted()
}

@Composable
actual fun notificationListenerEnabled(): Boolean {
    val enabled by NotificationListenerState.flow.collectAsStateWithLifecycle()
    return enabled
}

actual fun observeSpeakRunning(): StateFlow<Boolean> = SpeakService.isRunning

actual fun observeSpeakMasterEnabled(): StateFlow<Boolean> {
    SpeakState.refresh(app)
    return SpeakState.masterEnabled
}

actual fun toggleSpeakMaster(): PlatformResult<Boolean> =
    try {
        val nowEnabled = !Prefs.masterEnabled(app)
        Prefs.setMasterEnabled(app, nowEnabled)
        SpeakState.onMasterChanged(nowEnabled)
        if (!nowEnabled) runCatching { SpeakEngine.stopAll() }
        runCatching { NotificationSwitch.refresh(app) }
        PlatformResult.Success(nowEnabled)
    } catch (e: Exception) {
        PlatformResult.Unsupported
    }

actual fun observeSpeakSpeaking(): StateFlow<Boolean> = SpeakEngine.speakingState

actual fun stopSpeakCurrent() { runCatching { SpeakEngine.stopCurrent() } }

actual fun stopSpeakAll() { runCatching { SpeakEngine.stopAll() } }

actual fun observeSpeakVolumeStop(): StateFlow<Boolean> = SpeakState.volumeStop

actual fun setSpeakVolumeStop(enabled: Boolean) {
    runCatching {
        Prefs.setVolumeStop(app, enabled)
            SpeakState.onVolumeStopChanged(enabled)
            SpeakEngine.refreshSettings(app)
    }
}

actual fun observeSpeakShakeStop(): StateFlow<Boolean> = SpeakState.shakeStop

actual fun setSpeakShakeStop(enabled: Boolean) {
    runCatching {
        Prefs.setShakeStop(app, enabled)
            SpeakState.onShakeStopChanged(enabled)
            SpeakEngine.refreshSettings(app)
    }
}

actual fun observeShakeSensitivity(): StateFlow<Int> = SpeakState.shakeSensitivity

actual fun setShakeSensitivity(sensitivity: Int) {
    runCatching {
        Prefs.setShakeSensitivity(app, sensitivity)
        SpeakState.onShakeSensitivityChanged(sensitivity.coerceIn(0, 100))
    }
}

actual fun observeSpeakSelectedCount(): StateFlow<Int> = SpeakState.selectedCount

actual fun speakLegacyImportFailed(): Boolean =
    try {
        LegacyImport.importIfNeeded(app)
        SpeakState.refresh(app)
        LegacyImport.importFailed(app)
    } catch (e: Exception) {
        false
    }


@Composable
actual fun RefreshPermissions() {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // 打开/切回应用对账一次岛：过期卡死条、拔电漏
            // 广播的充电条、常驻状态按此刻真实状态清/恢复，
            // 不等下一条通知。ensureStarted 内部幂等。
            runCatching { IslandController.ensureStarted(app) }
            withContext(Dispatchers.IO) {
                while (isActive) {
                    PermissionStates.refreshAll()
                    NotificationListenerState.refresh()
                    // 悬浮窗权限翻转（授权/撤销）立刻刷新岛页状态，
                    // 并让岛对账：授权后充电常住/听歌常驻立即生效。
                    val granted = android.provider.Settings.canDrawOverlays(app)
                    if (islandOverlayFlow.value != granted) {
                        islandOverlayFlow.value = granted
                        runCatching {
                            IslandController.onPermissionMaybeChanged(app)
                        }
                    }
                    delay(1000)
                }
            }
        }
    }
}

actual fun openAppDetails() {
    IntentUtils.openAppDetailsSettings()
}

actual fun UiHost.launchApp(appId: String): PlatformResult<Boolean> {
    val intent =
        packageManager.getLaunchIntentForPackage(appId) ?: return PlatformResult.Success(false)
    startActivity(intent)
    return PlatformResult.Success(true)
}

actual suspend fun openRecents() {
    val context = privilegeContextFlow.value
    if (context?.keyevent(android.view.KeyEvent.KEYCODE_APP_SWITCH) != true) {
        ToastUtils.show(Res.string.recents_lock_manual_hint.getSync())
    }
}

actual fun openA11ySettings() {
    IntentUtils.openA11ySettings()
}

actual fun switchAutomator() {
    switchAutomatorService()
}

actual fun requestSpeakRebind() {
    // App opened / returned to foreground (MainActivity.onResume):
    // go through ensureListenerConnected, which probes the real
    // binding (a residual isRunning=true must not block recovery),
    // clears stale flags and climbs the full recovery ladder
    // (rebind, verify, toggle component) instead of one throttled
    // requestRebind that nobody verifies.
    if (!speakListenerGranted()) {
        return
    }
    runCatching { SpeakService.ensureListenerConnected(app) }
        .onFailure { LogUtils.e("speak ensure connected failed", it) }
}

actual fun setPrivilegedA11yEnabled(enabled: Boolean) {
    li.gkd.app.settings.SettingsRepository.updateSettings {
        it.copy(enablePrivilegedA11y = enabled)
    }
    li.gkd.app.service.switchA11yServiceForPrivilegeChange()
}

actual fun requestSpeakRebindManual() {
    if (SpeakService.isRunning.value) return
    val component = android.content.ComponentName(app, SpeakService::class.java)
    fun authorized() =
        speakListenerGranted()
    if (!authorized()) return
    // 手动点击才走完整链：先请系统重绑，等约 3 秒；
    // 还没运行就把朗读组件禁用再启用一次；仍不行跳通知使用权页，
    // 提示关掉再打开。组件切换前确认授权没有丢。
    runCatching {
        android.service.notification.NotificationListenerService.requestRebind(component)
    }.onFailure { LogUtils.e("speak manual rebind failed", it) }
    appScope.launch {
        delay(3000)
        if (SpeakService.isRunning.value || !authorized()) return@launch
        LogUtils.i("speak manual rebind: toggle component")
        runCatching {
            val pm = app.packageManager
            pm.setComponentEnabledSetting(
                component,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
            pm.setComponentEnabledSetting(
                component,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
        }.onFailure { LogUtils.e("speak component toggle failed", it) }
        delay(3000)
        if (SpeakService.isRunning.value || !authorized()) return@launch
        ToastUtils.show(
            Res.string.speak_rebind_manual_guide.getSync(),
            forced = true,
        )
        runCatching {
            val intent =
                android.content.Intent(
                    android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                ).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    val args = android.os.Bundle().apply {
                        putString(
                            ":settings:fragment_args_key",
                            component.flattenToShortString(),
                        )
                    }
                    putExtra(":settings:show_fragment_args", args)
                }
            app.startActivity(intent)
        }.onFailure { LogUtils.e("open notification listener settings failed", it) }
    }
}

actual fun dynamicColorAvailable() = AndroidTarget.S

private val islandEnabledFlow by lazy {
    MutableStateFlow(IslandPrefs.enabled(app))
}

actual fun islandSupported(): Boolean = true

actual fun observeIslandEnabled(): StateFlow<Boolean> {
    islandEnabledFlow.value = IslandPrefs.enabled(app)
    return islandEnabledFlow
}

actual fun setIslandEnabled(enabled: Boolean) {
    IslandPrefs.setEnabled(app, enabled)
    islandEnabledFlow.value = enabled
    runCatching { IslandController.onEnabledChanged(app) }
}

private val islandOverlayFlow by lazy {
    MutableStateFlow(android.provider.Settings.canDrawOverlays(app))
}

@Composable
actual fun islandOverlayGranted(): Boolean {
    // 每次组合先对一次真实值，授权页返回重组即是新状态；
    // RefreshPermissions 轮询翻转时 flow 推送也会触发重组。
    islandOverlayFlow.value = android.provider.Settings.canDrawOverlays(app)
    val granted by islandOverlayFlow.collectAsStateWithLifecycle()
    return granted
}

private val islandOffsetFlow by lazy {
    MutableStateFlow(IslandPrefs.offsetXDp(app) to IslandPrefs.offsetYDp(app))
}

actual fun observeIslandOffset(): StateFlow<Pair<Int, Int>> {
    islandOffsetFlow.value = IslandPrefs.offsetXDp(app) to IslandPrefs.offsetYDp(app)
    return islandOffsetFlow
}

actual fun setIslandOffset(xDp: Int, yDp: Int) {
    val x = xDp.coerceIn(-60, 60)
    val y = yDp.coerceIn(-44, 80)
    IslandPrefs.setOffset(app, x, y)
    islandOffsetFlow.value = x to y
    runCatching { IslandController.onOffsetChanged(app) }
}

actual fun islandPreview(title: String, body: String): Boolean =
    runCatching { IslandController.preview(app, title, body) }.getOrDefault(false)

actual fun islandPreviewWithReason(
    title: String,
    body: String,
): IslandLogic.PreviewResult =
    runCatching { IslandController.previewWithReason(app, title, body) }
        .getOrDefault(IslandLogic.PreviewResult.NO_PERMISSION)

actual fun observeIslandWindowStatus(): StateFlow<IslandLogic.WindowStatus> =
    IslandController.windowStatusFlow

private val islandChargingFlow by lazy {
    MutableStateFlow(IslandPrefs.chargingResident(app))
}

actual fun observeIslandChargingResident(): StateFlow<Boolean> {
    islandChargingFlow.value = IslandPrefs.chargingResident(app)
    return islandChargingFlow
}

actual fun setIslandChargingResident(resident: Boolean) {
    IslandPrefs.setChargingResident(app, resident)
    islandChargingFlow.value = resident
    runCatching { IslandController.onChargingResidentChanged(app) }
}

private val islandDndNoPopFlow by lazy {
    MutableStateFlow(IslandPrefs.dndNoPop(app))
}

actual fun observeIslandDndNoPop(): StateFlow<Boolean> {
    islandDndNoPopFlow.value = IslandPrefs.dndNoPop(app)
    return islandDndNoPopFlow
}

actual fun setIslandDndNoPop(noPop: Boolean) {
    IslandPrefs.setDndNoPop(app, noPop)
    islandDndNoPopFlow.value = noPop
}

private val islandSizeFlow by lazy {
    MutableStateFlow(IslandPrefs.sizeLevel(app))
}

actual fun observeIslandSize(): StateFlow<Int> {
    islandSizeFlow.value = IslandPrefs.sizeLevel(app)
    return islandSizeFlow
}

actual fun setIslandSize(level: Int) {
    val clamped = level.coerceIn(0, 2)
    IslandPrefs.setSizeLevel(app, clamped)
    islandSizeFlow.value = clamped
    runCatching { IslandController.onSizeChanged(app) }
}

private val islandWidthAdjustFlow by lazy {
    MutableStateFlow(IslandPrefs.widthAdjustDp(app))
}

actual fun observeIslandWidthAdjust(): StateFlow<Int> {
    islandWidthAdjustFlow.value = IslandPrefs.widthAdjustDp(app)
    return islandWidthAdjustFlow
}

actual fun setIslandWidthAdjust(adjustDp: Int) {
    val clamped = IslandLogic.clampWidthAdjust(adjustDp)
    IslandPrefs.setWidthAdjustDp(app, clamped)
    islandWidthAdjustFlow.value = clamped
    // 正显示立刻按新宽重画（与改大小档位同一路）。
    runCatching { IslandController.onSizeChanged(app) }
}

private val islandA11yOverlayFlow by lazy {
    MutableStateFlow(IslandPrefs.a11yOverlay(app))
}

actual fun observeIslandA11yOverlay(): StateFlow<Boolean> {
    islandA11yOverlayFlow.value = IslandPrefs.a11yOverlay(app)
    return islandA11yOverlayFlow
}

actual fun setIslandA11yOverlay(enabled: Boolean) {
    IslandPrefs.setA11yOverlay(app, enabled)
    islandA11yOverlayFlow.value = enabled
    runCatching { IslandController.onA11yOverlayChanged(app) }
}

actual fun observeIslandA11yRunning(): StateFlow<Boolean> =
    li.gkd.app.service.A11yService.isRunning

private val islandMascotFlow by lazy {
    MutableStateFlow(IslandPrefs.mascot(app))
}

actual fun observeIslandMascot(): StateFlow<Int> {
    islandMascotFlow.value = IslandPrefs.mascot(app)
    return islandMascotFlow
}

// 选图代次：连点两次选图，先完成的那次不能抢占后选的。
private val islandCustomPickGeneration =
    java.util.concurrent.atomic.AtomicInteger(0)
private val islandCustomPickLock = Any()

actual fun setIslandMascot(mascot: Int) {
    // 改选形象作废正在处理的选图：处理完不能把形象抢回自定义。
    // 选图完成自己调进来时递增无妨，之后不再对代次。
    synchronized(islandCustomPickLock) {
        islandCustomPickGeneration.incrementAndGet()
    }
    val clamped = IslandLogic.clampMascot(mascot)
    IslandPrefs.setMascot(app, clamped)
    islandMascotFlow.value = clamped
    runCatching { IslandController.onMascotSettingsChanged(app) }
}

private val islandMascotAnimationFlow by lazy {
    MutableStateFlow(IslandPrefs.mascotAnimation(app))
}

actual fun observeIslandMascotAnimation(): StateFlow<Boolean> {
    islandMascotAnimationFlow.value = IslandPrefs.mascotAnimation(app)
    return islandMascotAnimationFlow
}

actual fun setIslandMascotAnimation(enabled: Boolean) {
    IslandPrefs.setMascotAnimation(app, enabled)
    islandMascotAnimationFlow.value = enabled
    runCatching { IslandController.onMascotSettingsChanged(app) }
}

actual fun openIslandOverlaySettings() {
    runCatching {
        val intent = android.content.Intent(
            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:" + app.packageName),
        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(intent)
    }
}

private val islandCustomQuipFlow by lazy {
    MutableStateFlow(IslandPrefs.customQuip(app))
}

actual fun observeIslandCustomQuip(): StateFlow<String> {
    islandCustomQuipFlow.value = IslandPrefs.customQuip(app)
    return islandCustomQuipFlow
}

actual fun setIslandCustomQuip(quip: String) {
    IslandPrefs.setCustomQuip(app, quip)
    islandCustomQuipFlow.value = IslandPrefs.customQuip(app)
    // 只换词立刻上屏，不整幅重画、不重启呼吸动画。
    runCatching { IslandController.onMascotQuipChanged(app) }
}

actual fun pickIslandCustomMascot() {
    val generation = islandCustomPickGeneration.incrementAndGet()
    appScope.launch {
        // 系统相册选择器打不开（无相册应用/被系统拦）时回退
        // 文件选择器；两条路都失败明说，不静默像没反应。
        // 用户自己取消（返回空）不提示。
        val requests = runCatching {
            MainViewModel.requireCurrent().androidState.activityResults
        }.getOrNull()
        if (requests == null) {
            // 迟到的旧选择不弹提示，免得盖掉新选择的结果。
            if (generation == islandCustomPickGeneration.get()) {
                ToastUtils.show(
                    Res.string.island_mascot_picker_failed.getSync(),
                )
            }
            return@launch
        }
        val picked = runCatching { requests.pickImage() }
        val uri = if (picked.isSuccess) {
            picked.getOrNull() ?: return@launch
        } else {
            val fallback = runCatching {
                requests.openDocument("image/*")
            }
            if (fallback.isFailure) {
                if (generation ==
                    islandCustomPickGeneration.get()
                ) {
                    ToastUtils.show(
                        Res.string.island_mascot_picker_failed
                            .getSync(),
                    )
                }
                return@launch
            }
            fallback.getOrNull() ?: return@launch
        }
        // 读图/解码/写盘全在后台线程：主线程整读大图会卡界面，
        // 无上限整读还会内存溢出。流式限读 8MB，超了立刻停；
        // 解码先看尺寸再降采样到 512px 内（岛上只显示几十 dp），
        // 转存 PNG 保透明。任一步失败都提示且不切换形象，
        // 设置页不打勾、不留半成品文件。
        val saved = withContext(Dispatchers.IO) {
            runCatching {
                val limit = 8 * 1024 * 1024
                val bytes = app.contentResolver.openInputStream(uri)
                    ?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (out.size() + read > limit) {
                                return@use null
                            }
                            out.write(buffer, 0, read)
                        }
                        out.toByteArray()
                    } ?: return@runCatching false
                val bounds = android.graphics.BitmapFactory.Options()
                    .apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size, bounds,
                )
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    return@runCatching false
                }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) /
                    (sample * 2) >= 512
                ) {
                    sample *= 2
                }
                val decoded = android.graphics.BitmapFactory
                    .decodeByteArray(
                        bytes, 0, bytes.size,
                        android.graphics.BitmapFactory.Options().apply {
                            inSampleSize = sample
                        },
                    ) ?: return@runCatching false
                // EXIF 方向：竖拍照片按方向摆正，不横躺。
                val bitmap = runCatching {
                    val exif = android.media.ExifInterface(
                        java.io.ByteArrayInputStream(bytes),
                    )
                    val orientation = exif.getAttributeInt(
                        android.media.ExifInterface.TAG_ORIENTATION,
                        android.media.ExifInterface.ORIENTATION_NORMAL,
                    )
                    val matrix = android.graphics.Matrix()
                    when (orientation) {
                        android.media.ExifInterface.ORIENTATION_ROTATE_90 ->
                            matrix.postRotate(90f)
                        android.media.ExifInterface.ORIENTATION_ROTATE_180 ->
                            matrix.postRotate(180f)
                        android.media.ExifInterface.ORIENTATION_ROTATE_270 ->
                            matrix.postRotate(270f)
                        android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL ->
                            matrix.postScale(-1f, 1f)
                        android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL ->
                            matrix.postScale(1f, -1f)
                        android.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
                            matrix.postRotate(90f); matrix.postScale(-1f, 1f)
                        }
                        android.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
                            matrix.postRotate(270f); matrix.postScale(-1f, 1f)
                        }
                        else -> return@runCatching decoded
                    }
                    val rotated = android.graphics.Bitmap.createBitmap(
                        decoded, 0, 0, decoded.width, decoded.height,
                        matrix, true,
                    )
                    if (rotated !== decoded) decoded.recycle()
                    rotated
                }.getOrDefault(decoded)
                try {
                    val target = java.io.File(
                        app.filesDir, "island_mascot_custom.img",
                    )
                    // 并发选图各用各的临时文件，不共用 tmp 互相踩。
                    val temp = java.io.File.createTempFile(
                        "island_mascot_custom-", ".tmp", app.filesDir,
                    )
                    val written = temp.outputStream().use { out ->
                        bitmap.compress(
                            android.graphics.Bitmap.CompressFormat.PNG,
                            100, out,
                        )
                    }
                    // 落盘前再对代次：这期间又选了新图，
                    // 旧图直接丢弃，不覆盖新选择。
                    val applied = synchronized(islandCustomPickLock) {
                        written &&
                            generation ==
                            islandCustomPickGeneration.get() &&
                            temp.renameTo(target)
                    }
                    if (!applied) {
                        temp.delete()
                        // 被新选择取代不算失败，不弹失败提示。
                        return@runCatching generation !=
                            islandCustomPickGeneration.get()
                    }
                    true
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }.getOrDefault(false)
        }
        // 只有最新一次选择能切换形象/弹提示，迟到完成不抢占。
        if (generation != islandCustomPickGeneration.get()) {
            return@launch
        }
        if (saved) {
            setIslandMascot(IslandLogic.MASCOT_CUSTOM)
        } else {
            ToastUtils.show(
                Res.string.island_mascot_custom_failed.getSync(),
            )
        }
    }
}
