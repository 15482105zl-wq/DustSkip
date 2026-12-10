package li.gkd.app.platform.service

import li.gkd.app.service.StatusService
import li.gkd.app.settings.SettingsRepository

object ServiceController {
    fun setStatusEnabled(enabled: Boolean) {
        setEnabled(
            enabled = enabled,
            start = StatusService::start,
            stop = StatusService::stop,
        )
        SettingsRepository.updateSettings { it.copy(enableStatusService = enabled) }
    }

    private fun setEnabled(
        enabled: Boolean,
        start: () -> Unit,
        stop: () -> Unit,
    ) {
        if (enabled) start() else stop()
    }
}
