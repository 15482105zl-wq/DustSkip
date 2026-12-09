package li.gkd.app.notifreader

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * 系统 TTS 封装。模型照 VoiceNotify Service.kt 的 initTts/speak/onDoneSpeaking：
 * 语言 Locale.SIMPLIFIED_CHINESE，失败回退 Locale.CHINESE（CHANGE_LIST C3）；
 * 语速/音调每次 speak 前设置；音频焦点 AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK + USAGE_MEDIA；
 * UtteranceProgressListener 驱动队列；读完即关（shutdown），不常驻。
 * 落盘位置：gkd-app/src/androidMain/kotlin/li/gkd/app/notifreader/NotifReaderTts.kt
 */
class NotifReaderTts(context: Context) {
    companion object {
        private const val TAG = "NotifReaderTts"
    }

    private val appContext = context.applicationContext
    private val audioMan = appContext.getSystemService(AudioManager::class.java)
    private val audioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
    }

    private var tts: TextToSpeech? = null
    private var initFailed = false

    var onUtteranceStart: ((utteranceId: String) -> Unit)? = null
    var onUtteranceDone: ((utteranceId: String) -> Unit)? = null
    var onUtteranceError: ((utteranceId: String) -> Unit)? = null

    /** 异步初始化；回调在主线程触发。失败时 onInit(false)，调用方不重试、只记日志。 */
    fun init(onInit: (Boolean) -> Unit) {
        if (tts != null) {
            onInit(!initFailed)
            return
        }
        initFailed = false
        tts = TextToSpeech(appContext) { status ->
            if (status != TextToSpeech.SUCCESS) {
                Log.w(TAG, "TTS init failed, status=$status")
                shutdown()
                initFailed = true
                onInit(false)
                return@TextToSpeech
            }
            val engine = tts ?: run {
                onInit(false)
                return@TextToSpeech
            }
            val langStatus = engine.setLanguage(Locale.SIMPLIFIED_CHINESE)
            if (langStatus == TextToSpeech.LANG_MISSING_DATA ||
                langStatus == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                val fallback = engine.setLanguage(Locale.CHINESE)
                if (fallback == TextToSpeech.LANG_MISSING_DATA ||
                    fallback == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    // TODO(G3 真机核对)：机上无可用中文语音引擎时，UI 应引导用户安装语音引擎；
                    // 这里只记日志、不崩溃。
                    Log.w(TAG, "No Chinese TTS language available (SIMPLIFIED_CHINESE=$langStatus, CHINESE=$fallback)")
                    shutdown()
                    initFailed = true
                    onInit(false)
                    return@TextToSpeech
                }
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) {
                    onUtteranceStart?.invoke(utteranceId)
                }

                override fun onDone(utteranceId: String) {
                    onUtteranceDone?.invoke(utteranceId)
                }

                override fun onError(utteranceId: String) {
                    onUtteranceError?.invoke(utteranceId)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String, errorCode: Int) {
                    onUtteranceError?.invoke(utteranceId)
                }
            })
            onInit(true)
        }
    }

    /** 入队朗读。followMediaVolume=true 走媒体流音量，否则走通知流音量（v1 简化口径）。 */
    fun speak(message: String, utteranceId: String, settings: NotifReaderSettings): Boolean {
        val engine = tts ?: return false
        engine.setSpeechRate(settings.speed)
        engine.setPitch(settings.pitch)
        val params = Bundle().apply {
            putInt(
                TextToSpeech.Engine.KEY_PARAM_STREAM,
                if (settings.followMediaVolume) AudioManager.STREAM_MUSIC
                else AudioManager.STREAM_NOTIFICATION,
            )
        }
        return engine.speak(message, TextToSpeech.QUEUE_ADD, params, utteranceId) ==
            TextToSpeech.SUCCESS
    }

    /** 立即停读（摇晃静音 / 手动停止用）。不清空调用方的队列，队列由 service 管。 */
    fun stop() {
        try {
            tts?.stop()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "TTS stop failed", e)
        }
    }

    fun requestFocus(): Boolean {
        val result = audioMan.requestAudioFocus(audioFocusRequest)
        Log.d(TAG, "Audio focus request result=$result")
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
            result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
    }

    fun abandonFocus() {
        audioMan.abandonAudioFocusRequest(audioFocusRequest)
    }

    fun shutdown() {
        tts?.let { engine ->
            try {
                engine.stop()
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "TTS stop failed", e)
            }
            try {
                engine.shutdown()
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "TTS shutdown failed", e)
            }
        }
        tts = null
        initFailed = false
    }
}
