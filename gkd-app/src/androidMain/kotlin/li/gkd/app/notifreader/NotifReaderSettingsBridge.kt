package li.gkd.app.notifreader

import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import li.gkd.app.appScope
import li.gkd.app.settings.SettingsRepository

/**
 * 设置桥：把 commonMain SettingsStore 里的 notifReader* 字段拼成快照，供 androidMain 模块读。
 * 本文件之外的模块只依赖 NotifReaderSettings，不直接碰 SettingsStore。
 */
object NotifReaderSettingsBridge {
    val settingsFlow: StateFlow<NotifReaderSettings> =
        SettingsRepository.settings
            .map { it.toNotifReaderSettings() }
            .stateIn(
                appScope,
                SharingStarted.Eagerly,
                SettingsRepository.settings.value.toNotifReaderSettings(),
            )
}
