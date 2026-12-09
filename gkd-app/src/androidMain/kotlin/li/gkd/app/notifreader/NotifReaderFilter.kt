package li.gkd.app.notifreader

import android.media.AudioManager

/**
 * 通知过滤：纯函数（设备状态由调用方传入，不直接碰系统服务，方便单测）。
 * 判定顺序照 VoiceNotify Service.ignore()：安静时段 → 静音 → 通话 → 屏幕 → 耳机；
 * 另加总开关、白名单、摇晃静音；长度截断与模板拼装也在此。
 * 落盘位置：gkd-app/src/androidMain/kotlin/li/gkd/app/notifreader/NotifReaderFilter.kt
 */
object NotifReaderFilter {
    enum class Reason {
        DISABLED, APP_NOT_SELECTED, QUIET_HOURS, SILENT_MODE, IN_CALL,
        SCREEN_OFF, SCREEN_ON, HEADSET_REQUIRED, SHAKE_MUTED,
    }

    data class Input(
        val packageName: String,
        val title: String?,
        val text: String?,
        val appLabel: String,
        /** 当天分钟数（0–1439）。 */
        val nowMin: Int,
        val ringerMode: Int,
        val inCall: Boolean,
        val screenOn: Boolean,
        val headsetOn: Boolean,
        val shakeMutedUntilMs: Long,
        val nowMs: Long,
    )

    /** 全量判定（含总开关与白名单）。返回 null 表示通过。 */
    fun check(settings: NotifReaderSettings, input: Input): Reason? {
        if (!settings.enabled) return Reason.DISABLED
        if (input.packageName !in settings.appIds) return Reason.APP_NOT_SELECTED
        return checkRuntime(settings, input)
    }

    /** 运行时判定（不含总开关与白名单）：供设备状态变化时复查当前朗读用。返回 null 表示通过。 */
    fun checkRuntime(settings: NotifReaderSettings, input: Input): Reason? {
        if (input.nowMs < input.shakeMutedUntilMs) return Reason.SHAKE_MUTED
        if (settings.quietHoursEnabled &&
            inQuietHours(settings.quietStartMin, settings.quietEndMin, input.nowMin)
        ) return Reason.QUIET_HOURS
        if (settings.skipInSilent &&
            (input.ringerMode == AudioManager.RINGER_MODE_SILENT ||
                input.ringerMode == AudioManager.RINGER_MODE_VIBRATE)
        ) return Reason.SILENT_MODE
        // v1 固定行为：通话中一律不读（plan §7.2，无开关）。
        if (input.inCall) return Reason.IN_CALL
        if (!settings.readWhenScreenOff && !input.screenOn) return Reason.SCREEN_OFF
        if (!settings.readWhenScreenOn && input.screenOn) return Reason.SCREEN_ON
        if (settings.headsetOnly && !input.headsetOn) return Reason.HEADSET_REQUIRED
        return null
    }

    /** 安静时段判定：支持跨午夜；start == end 视为未设置（不禁）。 */
    fun inQuietHours(startMin: Int, endMin: Int, nowMin: Int): Boolean {
        if (startMin == endMin) return false
        return if (startMin < endMin) {
            nowMin in startMin until endMin
        } else {
            nowMin >= startMin || nowMin < endMin
        }
    }

    /**
     * 按模板拼朗读文本；空模板时按 readMode 默认拼法（全文：应用名 + 标题 + 正文，空白段跳过；
     * 只读应用名：仅应用名）；拼完空白返回 null（调用方不朗读）。
     * 长度上限 maxLength：<= 0 不限，否则按字符截断。
     */
    fun buildMessage(
        settings: NotifReaderSettings,
        appLabel: String,
        title: String?,
        text: String?,
    ): String? {
        val raw = if (settings.template.isBlank()) {
            when (settings.readMode) {
                NotifReaderSettings.READ_MODE_APP_ONLY -> appLabel
                else -> listOfNotNull(
                    appLabel,
                    title?.takeIf { it.isNotBlank() },
                    text?.takeIf { it.isNotBlank() },
                ).joinToString(" ")
            }
        } else {
            settings.template
                .replace("{app}", appLabel)
                .replace("{title}", title.orEmpty())
                .replace("{text}", text.orEmpty())
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val max = settings.maxLength
        return if (max > 0 && trimmed.length > max) trimmed.substring(0, max) else trimmed
    }
}
