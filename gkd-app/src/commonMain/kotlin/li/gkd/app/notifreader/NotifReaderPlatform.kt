package li.gkd.app.notifreader

import kotlinx.coroutines.flow.StateFlow

/**
 * 通知朗读的平台缝（expect，commonMain 只声明，不碰 Android API）。
 * 实现见同目录 androidMain 文件 NotifReaderPlatform-android.kt。
 * 落盘位置：gkd-app/src/commonMain/kotlin/li/gkd/app/notifreader/NotifReaderPlatform.kt
 */
expect object NotifReaderPlatform {
    /** 是否已授予通知访问权限（系统设置里的开关）。 */
    val listenerAccessGranted: StateFlow<Boolean>

    /** 刷新一次授权状态（设置页出现、从系统设置页返回后调用）。 */
    fun refreshAccess()

    /** 打开系统通知访问设置页（Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS）。 */
    fun openListenerSettings()

    /** 手动停止当前朗读（清空队列 + 停 TTS）。 */
    fun stopReading()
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
