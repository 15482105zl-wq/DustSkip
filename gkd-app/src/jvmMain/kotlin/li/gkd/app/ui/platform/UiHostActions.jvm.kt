package li.gkd.app.ui.platform

import li.gkd.app.DesktopRuntime
import li.gkd.app.SimulatedService
import li.gkd.app.platform.PlatformResult

actual fun UiHost.setStatusServiceEnabled(enabled: Boolean) {
    DesktopRuntime.requireCurrent().services.setEnabled(SimulatedService.Status, enabled)
}

// VoiceNotify is Android only; there is no Desktop equivalent.
actual fun UiHost.openVoiceNotifySettings(): PlatformResult<Unit> = PlatformResult.Unsupported

actual fun UiHost.openVoiceNotifyAppList(): PlatformResult<Unit> = PlatformResult.Unsupported

actual fun UiHost.sendVoiceNotifyTestNotification(): PlatformResult<Unit> =
    PlatformResult.Unsupported

actual fun UiHost.openNotificationListenerSettings(): PlatformResult<Unit> =
    PlatformResult.Unsupported
