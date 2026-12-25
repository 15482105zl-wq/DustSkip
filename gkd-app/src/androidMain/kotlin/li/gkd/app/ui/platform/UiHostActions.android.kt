package li.gkd.app.ui.platform

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.provider.Settings
import li.gkd.app.app
import li.gkd.app.platform.PlatformResult
import li.gkd.app.platform.service.ServiceController
import li.gkd.app.resources.*
import com.dustan.skipread.speak.SpeakEngine
import com.dustan.skipread.speak.SpeakService
import li.gkd.app.ui.androidState
import li.gkd.app.ui.share.launchUi
import li.gkd.app.util.ToastUtils

actual fun UiHost.setStatusServiceEnabled(enabled: Boolean) {
    if (enabled) mainVm.scope.launchUi { mainVm.androidState.enableStatusService() }
    else ServiceController.setStatusEnabled(false)
}

actual fun UiHost.speakTest(): PlatformResult<Unit> {
    // Manual test is an exception to pause / quiet / silent rules,
    // but never talks over a phone call.
    if (SpeakEngine.isInCall(app)) {
        ToastUtils.show(Res.string.speak_test_in_call.getSync())
        return PlatformResult.Success(Unit)
    }
    // Volume 0 would look like a silent failure; say so instead.
    val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    if (audio != null && audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
        ToastUtils.show(Res.string.speak_test_volume_zero.getSync(), forced = true)
        return PlatformResult.Success(Unit)
    }
    SpeakEngine.speak(app, Res.string.speak_test_text.getSync()) { outcome ->
        when (outcome) {
            SpeakEngine.Outcome.FAILED_NO_CHINESE_VOICE ->
                ToastUtils.show(Res.string.speak_no_chinese_voice.getSync(), forced = true)
            SpeakEngine.Outcome.FAILED ->
                ToastUtils.show(Res.string.speak_test_failed.getSync(), forced = true)
            else -> Unit
        }
    }
    return PlatformResult.Success(Unit)
}

actual fun UiHost.openNotificationListenerSettings(): PlatformResult<Unit> {
    // The ":settings:show_fragment_args" / ":settings:fragment_args_key"
    // extras highlight this app's reading service when Settings opens.
    val intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            val serviceId =
                ComponentName(app, SpeakService::class.java).flattenToShortString()
            val args = Bundle().apply { putString(":settings:fragment_args_key", serviceId) }
            putExtra(":settings:show_fragment_args", args)
        }
    startActivity(intent)
    return PlatformResult.Success(Unit)
}
