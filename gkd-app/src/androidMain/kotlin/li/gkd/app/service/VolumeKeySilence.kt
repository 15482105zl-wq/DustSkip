package li.gkd.app.service

import android.view.KeyEvent
import com.pilot51.voicenotify.Service
import li.gkd.app.settings.SettingsRepository

/**
 * 音量键静音：音量静音开关开着时，按音量上/下键停止当前朗读。
 * 键从不吞掉（永远返回 false），音量照常调。
 * 无障碍模式走主无障碍服务，自动化模式走配套服务，两处共用这里。
 */
fun handleVolumeKeySilence(event: KeyEvent): Boolean {
    if (
        event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            SettingsRepository.settings.value.volumeKeySilence
    ) {
        Service.stopSpeaking()
    }
    return false
}
