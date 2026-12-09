package li.gkd.app.ui.platform

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import com.pilot51.voicenotify.Service
import li.gkd.app.app
import li.gkd.app.platform.PlatformResult
import li.gkd.app.platform.service.ServiceController
import li.gkd.app.ui.androidState
import li.gkd.app.ui.share.launchUi

actual fun UiHost.setStatusServiceEnabled(enabled: Boolean) {
    if (enabled) mainVm.scope.launchUi { mainVm.androidState.enableStatusService() }
    else ServiceController.setStatusEnabled(false)
}

actual fun UiHost.openVoiceNotifySettings(): PlatformResult<Unit> {
    app.startVoiceNotifyLogging()
    val intent =
        Intent().apply {
            component =
                ComponentName(
                    packageName,
                    "com.pilot51.voicenotify.MainActivity",
                )
        }
    startActivity(intent)
    return PlatformResult.Success(Unit)
}

actual fun UiHost.openNotificationListenerSettings(): PlatformResult<Unit> {
    // VoiceNotify's PermissionHelper.notificationListenerSettingsIntent, verbatim:
    // the ":settings:show_fragment_args" / ":settings:fragment_args_key" extras
    // highlight this app's VoiceNotify service when Settings opens.
    val intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            val serviceId =
                ComponentName(app, Service::class.java).flattenToShortString()
            val args = Bundle().apply { putString(":settings:fragment_args_key", serviceId) }
            putExtra(":settings:show_fragment_args", args)
        }
    startActivity(intent)
    return PlatformResult.Success(Unit)
}
