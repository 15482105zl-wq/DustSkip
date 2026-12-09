package li.gkd.app.ui.platform

import android.content.ComponentName
import android.content.Intent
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
