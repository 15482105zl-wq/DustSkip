package li.gkd.app.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.util.Log
import android.view.Display
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import li.gkd.app.notifreader.NotifReaderFilter
import li.gkd.app.notifreader.NotifReaderPlatform
import li.gkd.app.notifreader.NotifReaderQueue
import li.gkd.app.notifreader.NotifReaderSettings
import li.gkd.app.notifreader.NotifReaderSettingsBridge
import li.gkd.app.notifreader.NotifReaderShake
import li.gkd.app.MainActivity
import li.gkd.app.notifreader.NotifReaderTts
import li.gkd.app.resources.*
import java.util.Calendar
import java.util.concurrent.Executors

/**
 * 通知朗读服务。模型照 VoiceNotify Service.kt（pilot51/voicenotify，Apache-2.0，HEAD 实查），
 * 按 CHANGE_LIST.md C2 裁剪为 v1 范围：
 * - 只做通知监听 + TTS 朗读；不做 VoiceNotify 的逐应用独立设置、require/ignore 文本、
 *   重复朗读（repeater）、通知日志、快捷磁贴、小组件——那些都不在 plan §7.2 的 v1 清单里；
 * - 设置只读一份全局快照（NotifReaderSettingsBridge），按应用选只用白名单包名集合；
 * - 群组摘要通知固定忽略（VoiceNotify 默认行为，v1 无开关）；
 * - 通话中固定不读（plan §7.2，无开关）。
 * 落盘位置：gkd-app/src/androidMain/kotlin/li/gkd/app/service/NotifReaderService.kt
 * （与 A11yService.kt 同目录）。
 */
class NotifReaderService : NotificationListenerService() {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = NotifReaderQueue()
    private val tts by lazy { NotifReaderTts(applicationContext) }
    private val shake by lazy { NotifReaderShake(applicationContext) }
    private lateinit var audioMan: AudioManager
    private lateinit var telephonyMan: TelephonyManager
    private val stateReceiver = DeviceStateReceiver()
    private var shouldRequestFocus = false

    @Volatile
    private var shakeMutedUntilMs = 0L

    private val phoneStateListener by lazy {
        @Suppress("DEPRECATION")
        object : PhoneStateListener() {
            @Deprecated("Deprecated in Java")
            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                if (isPhoneStateInCall(state)) stopCurrentSpeech()
            }
        }
    }

    private val audioModeListener by lazy {
        AudioManager.OnModeChangedListener { mode ->
            if (isAudioModeInCall(mode)) stopCurrentSpeech()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instanceFlow.value = this
        tts.onUtteranceDone = { utteranceId ->
            ioScope.launch {
                utteranceId.toLongOrNull()?.let { queue.remove(it) }
                if (queue.isEmpty()) onDoneSpeaking()
            }
        }
        tts.onUtteranceError = { utteranceId ->
            Log.w(TAG, "TTS error on utterance $utteranceId")
            ioScope.launch {
                utteranceId.toLongOrNull()?.let { queue.remove(it) }
                if (queue.isEmpty()) onDoneSpeaking()
            }
        }
    }

    override fun onDestroy() {
        ioScope.cancel()
        if (instanceFlow.value === this) instanceFlow.value = null
        super.onDestroy()
    }

    override fun onListenerConnected() {
        Log.i(TAG, "NotifReader listener connected")
        if (isRunning.value) return
        audioMan = getSystemService(AudioManager::class.java)
        if (usePhoneState) {
            telephonyMan = getSystemService(TelephonyManager::class.java)
            @Suppress("DEPRECATION")
            telephonyMan.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE)
        } else {
            audioMan.addOnModeChangedListener(
                Executors.newSingleThreadExecutor(),
                audioModeListener,
            )
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        // 三参版（API 33+）显式声明不导出；低版本走两参版（5 个 action 全是系统保护广播，不抛错）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(stateReceiver, filter)
        }
        shake.onShake = {
            Log.i(TAG, "TTS silenced by shake")
            shakeMutedUntilMs = System.currentTimeMillis() + NotifReaderShake.MUTE_DURATION_MS
            stopCurrentSpeech()
        }
        setInitialized(true)
    }

    override fun onListenerDisconnected() {
        Log.i(TAG, "NotifReader listener disconnected")
        if (isRunning.value) {
            if (usePhoneState) {
                @Suppress("DEPRECATION")
                telephonyMan.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE)
            } else {
                audioMan.removeOnModeChangedListener(audioModeListener)
            }
            unregisterReceiver(stateReceiver)
            setInitialized(false)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        ioScope.launch {
            val settings = NotifReaderSettingsBridge.settingsFlow.value
            if (!settings.enabled) return@launch
            val notification = sbn.notification
            // 群组摘要是子通知的重复，固定忽略（VoiceNotify 默认行为）。
            if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return@launch
            val appLabel = runCatching {
                packageManager.getApplicationInfo(sbn.packageName, 0)
                    .let { packageManager.getApplicationLabel(it).toString() }
            }.getOrNull() ?: sbn.packageName
            val extras = notification.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            val text = bigText?.takeIf { it.isNotBlank() }
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val now = Calendar.getInstance()
            val input = NotifReaderFilter.Input(
                packageName = sbn.packageName,
                title = title,
                text = text,
                appLabel = appLabel,
                nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE),
                ringerMode = audioMan.ringerMode,
                inCall = isInCall(),
                screenOn = isScreenOn(),
                headsetOn = isHeadsetOn(),
                shakeMutedUntilMs = shakeMutedUntilMs,
                nowMs = System.currentTimeMillis(),
            )
            val reason = NotifReaderFilter.check(settings, input)
            if (reason != null) {
                Log.d(TAG, "Skip ${sbn.packageName}: $reason")
                return@launch
            }
            val message = NotifReaderFilter.buildMessage(settings, appLabel, title, text)
                ?: return@launch
            val wasEmpty = queue.isEmpty()
            val id = queue.enqueue(
                NotifReaderQueue.Item(sbn.packageName, title, text, message, sbn.postTime)
            ) ?: return@launch
            speak(id, message, settings, wasEmpty)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {}

    private fun speak(id: Long, message: String, settings: NotifReaderSettings, wasEmpty: Boolean) {
        if (wasEmpty) {
            if (settings.shakeToMute) shake.enable()
            shouldRequestFocus = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                startForeground(
                    FOREGROUND_ID,
                    createForegroundNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            }
            tts.requestFocus()
        }
        tts.init { ok ->
            ioScope.launch {
                if (!ok) {
                    // TTS 初始化失败不是静默丢弃：记 error 日志并把失败状态暴露给设置页显示。
                    Log.e(TAG, "TTS init failed, dropping utterance $id")
                    NotifReaderPlatform.reportTtsFailed(true)
                    queue.remove(id)
                    if (queue.isEmpty()) onDoneSpeaking()
                    return@launch
                }
                NotifReaderPlatform.reportTtsFailed(false)
                val spoken = tts.speak(message, id.toString(), settings)
                if (!spoken) {
                    Log.w(TAG, "TTS speak failed for utterance $id")
                    queue.remove(id)
                    if (queue.isEmpty()) onDoneSpeaking()
                }
            }
        }
    }

    /** 读完一整条队列后的收尾：放音频焦点、关摇晃监听、关 TTS、撤前台通知。 */
    private fun onDoneSpeaking() {
        if (shouldRequestFocus) {
            tts.abandonFocus()
            shouldRequestFocus = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
        }
        shake.disable()
        tts.shutdown()
    }

    /** 停掉当前朗读并清空队列（摇晃静音 / 通话打断 / 手动停止用）。 */
    private fun stopCurrentSpeech() {
        ioScope.launch {
            queue.clear()
            tts.stop()
            onDoneSpeaking()
        }
    }

    /** 设备状态变化时复查当前朗读：若按运行时规则已不该读，停掉它。 */
    private fun stopCurrentSpeechIfIgnored() {
        ioScope.launch {
            val current = queue.snapshot().firstOrNull() ?: return@launch
            val settings = NotifReaderSettingsBridge.settingsFlow.value
            val now = Calendar.getInstance()
            val input = NotifReaderFilter.Input(
                packageName = current.packageName,
                title = current.title,
                text = current.text,
                appLabel = "",
                nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE),
                ringerMode = audioMan.ringerMode,
                inCall = isInCall(),
                screenOn = isScreenOn(),
                headsetOn = isHeadsetOn(),
                shakeMutedUntilMs = shakeMutedUntilMs,
                nowMs = System.currentTimeMillis(),
            )
            if (NotifReaderFilter.checkRuntime(settings, input) != null) stopCurrentSpeech()
        }
    }

    private fun createForegroundNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(FOREGROUND_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    FOREGROUND_CHANNEL_ID,
                    Res.string.notif_reader_fg_channel_name.getSync(),
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    description = Res.string.notif_reader_fg_channel_desc.getSync()
                },
            )
        }
        // 点通知打开 app 首页；图标待 A4 定稿后换成 app 图标。
        val pendingIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Builder(this, FOREGROUND_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(Res.string.notif_reader_fg_title.getSync())
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
    }

    private fun isScreenOn(): Boolean =
        applicationContext.getSystemService(PowerManager::class.java).isInteractive &&
            applicationContext.getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY).state == Display.STATE_ON

    private val audioDeviceTypes by lazy {
        mutableListOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        ).apply {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return@apply
            add(AudioDeviceInfo.TYPE_USB_HEADSET)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@apply
            add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        }.toTypedArray()
    }

    private fun isHeadsetOn(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            audioMan.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type in audioDeviceTypes
            }
        } else {
            @Suppress("DEPRECATION")
            audioMan.isBluetoothA2dpOn || audioMan.isWiredHeadsetOn
        }
    }

    private fun isAudioModeInCall(mode: Int = audioMan.mode): Boolean {
        if (mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
        ) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            (mode == AudioManager.MODE_CALL_REDIRECT ||
                mode == AudioManager.MODE_COMMUNICATION_REDIRECT)
        ) return true
        return false
    }

    private fun isPhoneStateInCall(
        state: Int = if (applicationContext.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            @Suppress("DEPRECATION")
            telephonyMan.callState
        } else -1
    ) = state == TelephonyManager.CALL_STATE_OFFHOOK

    private fun isInCall(): Boolean {
        if (isAudioModeInCall()) return true
        if (usePhoneState && isPhoneStateInCall()) return true
        return false
    }

    private inner class DeviceStateReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                // 亮/灭屏本身不打断当前朗读（VoiceNotify 同款：只取消 repeater，本模块无 repeater）。
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF -> return
                // 耳机插拔 / 蓝牙连接变化：复查当前朗读是否还该读。
                else -> stopCurrentSpeechIfIgnored()
            }
        }
    }

    private fun setInitialized(initialized: Boolean) {
        isRunning.value = initialized
    }

    companion object {
        private const val TAG = "NotifReaderService"
        private const val FOREGROUND_ID = 1
        private const val FOREGROUND_CHANNEL_ID = "skipread-notifreader"
        private val usePhoneState = Build.VERSION.SDK_INT < Build.VERSION_CODES.S

        val isRunning: StateFlow<Boolean>
            field = MutableStateFlow(false)

        val instanceFlow: StateFlow<NotifReaderService?>
            field = MutableStateFlow(null)

        val instance: NotifReaderService?
            get() = instanceFlow.value

        /** 手动停止当前朗读（设置页“停止朗读”按钮经 NotifReaderPlatform 调这里）。 */
        fun stopReading() {
            instance?.stopCurrentSpeech()
        }
    }
}
