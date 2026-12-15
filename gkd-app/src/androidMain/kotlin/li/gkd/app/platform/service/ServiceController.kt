package li.gkd.app.platform.service

import li.gkd.app.service.StatusService
import li.gkd.app.settings.SettingsRepository

object ServiceController {
    fun setStatusEnabled(enabled: Boolean) {
        setEnabled(
            enabled = enabled,
            start = { StatusService.start() },
            stop = StatusService::stop,
        )
        // 手动开关即定版：迁移标记一并置位，之后不再被迁移重新打开。
        SettingsRepository.updateSettings {
            it.copy(enableStatusService = enabled, statusServiceKeepAliveMigrated = true)
        }
    }

    private fun setEnabled(
        enabled: Boolean,
        start: () -> Unit,
        stop: () -> Unit,
    ) {
        if (enabled) start() else stop()
    }
}
