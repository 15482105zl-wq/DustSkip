package li.gkd.app.notifreader

import li.gkd.app.settings.SettingsStore

/**
 * 通知朗读设置快照（纯 Kotlin，不含 Android API，放 commonMain，androidMain 与 UI 共用）。
 * 字段本体在 commonMain SettingsStore，这里是快照形态：
 * 服务读它，设置页写它，桥（NotifReaderSettingsBridge，androidMain）负责两者互转。
 */
data class NotifReaderSettings(
    val enabled: Boolean = false,
    /** 白名单包名集合。空 = 一个都不读（须用户在设置页勾选；首次开启总开关时 UI 预勾建议应用）。 */
    val appIds: Set<String> = emptySet(),
    /** 0 全文 / 1 只读应用名；template 非空时 template 优先，readMode 不生效。 */
    val readMode: Int = 0,
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    /** true = 跟随媒体音量（STREAM_MUSIC）；false = 走通知流音量（STREAM_NOTIFICATION，v1 简化口径）。 */
    val followMediaVolume: Boolean = true,
    val quietHoursEnabled: Boolean = false,
    /** 安静时段起止（当天分钟数）。默认 23:00–07:00；起止相等视为未设置。v2 默认关。 */
    val quietStartMin: Int = 1380,
    val quietEndMin: Int = 420,
    /** 摇晃静音：摇一摇停读并静音 30 秒。 */
    val shakeToMute: Boolean = false,
    /** 朗读长度上限（字符数）；0 或负数表示不限。默认 500（VoiceNotify 同款）。 */
    val maxLength: Int = 500,
    val readWhenScreenOff: Boolean = true,
    val readWhenScreenOn: Boolean = true,
    /** true = 只有戴耳机才读。 */
    val headsetOnly: Boolean = false,
    /** true = 静音/振动模式下不读。v2 默认 false：振动也读（VoiceNotify 需手动开，咱们默认开）。 */
    val skipInSilent: Boolean = false,
    /** 自定义模板，可用占位 {app} {title} {text}；空字符串表示用 readMode 默认拼法。 */
    val template: String = "",
) {
    companion object {
        const val READ_MODE_FULL = 0
        const val READ_MODE_APP_ONLY = 1
    }
}

/** SettingsStore -> 快照（16 个字段一一对应，缺一不可）。 */
fun SettingsStore.toNotifReaderSettings() =
    NotifReaderSettings(
        enabled = notifReaderEnabled,
        appIds = notifReaderAppIds,
        readMode = notifReaderReadMode,
        speed = notifReaderSpeed,
        pitch = notifReaderPitch,
        followMediaVolume = notifReaderFollowMediaVolume,
        quietHoursEnabled = notifReaderQuietHoursEnabled,
        quietStartMin = notifReaderQuietStartMin,
        quietEndMin = notifReaderQuietEndMin,
        shakeToMute = notifReaderShakeToMute,
        maxLength = notifReaderMaxLength,
        readWhenScreenOff = notifReaderReadWhenScreenOff,
        readWhenScreenOn = notifReaderReadWhenScreenOn,
        headsetOnly = notifReaderHeadsetOnly,
        skipInSilent = notifReaderSkipInSilent,
        template = notifReaderTemplate,
    )

/** 快照 -> SettingsStore（设置页写回用）。 */
fun SettingsStore.copyFromNotifReader(settings: NotifReaderSettings) =
    copy(
        notifReaderEnabled = settings.enabled,
        notifReaderAppIds = settings.appIds,
        notifReaderReadMode = settings.readMode,
        notifReaderSpeed = settings.speed,
        notifReaderPitch = settings.pitch,
        notifReaderFollowMediaVolume = settings.followMediaVolume,
        notifReaderQuietHoursEnabled = settings.quietHoursEnabled,
        notifReaderQuietStartMin = settings.quietStartMin,
        notifReaderQuietEndMin = settings.quietEndMin,
        notifReaderShakeToMute = settings.shakeToMute,
        notifReaderMaxLength = settings.maxLength,
        notifReaderReadWhenScreenOff = settings.readWhenScreenOff,
        notifReaderReadWhenScreenOn = settings.readWhenScreenOn,
        notifReaderHeadsetOnly = settings.headsetOnly,
        notifReaderSkipInSilent = settings.skipInSilent,
        notifReaderTemplate = settings.template,
    )
