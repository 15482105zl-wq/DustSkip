package li.gkd.app.notifreader

import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.settings.SettingsRepository

/**
 * 通知朗读的平台缝（expect，commonMain 只声明，不碰 Android API）。
 * 实现见同目录 androidMain 文件 NotifReaderPlatform-android.kt。
 * 落盘位置：gkd-app/src/commonMain/kotlin/li/gkd/app/notifreader/NotifReaderPlatform.kt
 */
expect object NotifReaderPlatform {
    /** 是否已授予通知访问权限（系统设置里的开关）。 */
    val listenerAccessGranted: StateFlow<Boolean>

    /** 监听服务是否已连接（系统真的把通知交给咱们了；开关开了 ≠ 已连接）。 */
    val listenerConnected: StateFlow<Boolean>

    /** TTS 初始化最近一次是否失败（供设置页/引导页显示“语音引擎不可用”）。 */
    val ttsInitFailed: StateFlow<Boolean>

    /** 刷新一次授权状态（设置页出现、从系统设置页返回后调用）。 */
    fun refreshAccess()

    /** 打开系统通知访问设置页（Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS）。 */
    fun openListenerSettings()

    /** 授权已给但监听还没连上时，让系统重绑一次（自救）。 */
    fun requestRebind()

    /** 打开系统 TTS 语音数据安装页。 */
    fun openTtsDataInstall()

    /** 当场念一句测试语（引导页“试一试”用，直接走 TTS，不经过通知监听）。 */
    fun testSpeak(text: String)

    /** 手动停止当前朗读（清空队列 + 停 TTS）。 */
    fun stopReading()
}

/**
 * 首次开启总开关时的种子化：先等应用列表加载完，再把已装的建议应用（微信/QQ/短信/电话）
 * 写进白名单。只在“从关到开”这一下做，之后不再自动补；列表没加载完时绝不写空集。
 */
suspend fun enableNotifReaderWithSeed() {
    val current = SettingsRepository.settings.value.toNotifReaderSettings()
    if (current.enabled) return
    val seeded =
        loadNotifReaderApps()
            .map { it.packageName }
            .filter { it in SUGGESTED_APP_PACKAGES }
            .toSet()
    SettingsRepository.updateSettings {
        val latest = it.toNotifReaderSettings()
        it.copyFromNotifReader(
            latest.copy(
                enabled = true,
                appIds = if (latest.appIds.isEmpty()) seeded else latest.appIds,
            ),
        )
    }
}

/** 已装应用选项（供设置页多选）。label 为空时调用方用 packageName 兜底。 */
data class NotifReaderAppChoice(val packageName: String, val label: String)

/** 取已装应用列表（v1 口径：有桌面图标的应用，即 ACTION_MAIN + CATEGORY_LAUNCHER）。 */
expect suspend fun loadNotifReaderApps(): List<NotifReaderAppChoice>

/**
 * 首次开启总开关时建议勾选的应用（包名候选，按命中已装的才勾）。
 * 微信/QQ 包名稳定；短信/电话各厂商包名不一，候选列了常见的几个，没命中的不勾。
 * TODO(G3 真机核对)：在 iQOO/小米/华为上确认短信与电话的实际包名，补进候选。
 */
val SUGGESTED_APP_PACKAGES: List<String>
    get() = listOf(
        "com.tencent.mm", // 微信
        "com.tencent.mobileqq", // QQ
        "com.android.mms", // AOSP 短信
        "com.google.android.apps.messaging", // Google 信息
        "com.android.dialer", // AOSP 电话
        "com.google.android.dialer", // Google 电话
    )
