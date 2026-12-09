package li.gkd.app.notifreader

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import li.gkd.app.service.NotifReaderService

/**
 * NotifReaderPlatform 的 androidMain 实现。
 * 落盘位置：gkd-app/src/androidMain/kotlin/li/gkd/app/notifreader/NotifReaderPlatform-android.kt
 *
 * TODO(接线，fork 后)：
 *  1. init() 须在 Application.onCreate 里调一次（Application 类名按 gkd-android 现有代码填，
 *     不要 new 一个 Application）；
 *  2. loadNotifReaderApps 的口径（launcher 应用）与 GKD 规则页的应用列表口径是否一致，
 *     落盘时核对一次——若 GKD 已有现成的已装应用查询，复用它，不要另起一套。
 */
actual object NotifReaderPlatform {
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun appContextOrNull(): Context? = appContext

    private val _access = MutableStateFlow(false)
    actual val listenerAccessGranted: StateFlow<Boolean> = _access

    actual val listenerConnected: StateFlow<Boolean> = NotifReaderService.isRunning

    private val _ttsFailed = MutableStateFlow(false)
    actual val ttsInitFailed: StateFlow<Boolean> = _ttsFailed

    /** 服务/试听把 TTS 初始化失败报给 UI（androidMain 内部用，不进 expect）。 */
    fun reportTtsFailed(failed: Boolean) {
        _ttsFailed.value = failed
    }

    // 引导页“试一试”用的独立 TTS 实例，不走监听服务；读完即关。
    private var testTts: NotifReaderTts? = null

    actual fun refreshAccess() {
        val context = appContext ?: return
        val cn = ComponentName(context, NotifReaderService::class.java)
        _access.value = context.getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(cn)
    }

    actual fun openListenerSettings() {
        val context = appContext ?: return
        context.startActivity(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }

    actual fun requestRebind() {
        val context = appContext ?: return
        NotificationListenerService.requestRebind(
            ComponentName(context, NotifReaderService::class.java),
        )
    }

    actual fun openTtsDataInstall() {
        val context = appContext ?: return
        context.startActivity(
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    }

    actual fun testSpeak(text: String) {
        val context = appContext ?: return
        val tts = testTts ?: NotifReaderTts(context).also { testTts = it }
        tts.onUtteranceDone = {
            tts.shutdown()
            testTts = null
        }
        tts.onUtteranceError = {
            tts.shutdown()
            testTts = null
        }
        tts.init { ok ->
            _ttsFailed.value = !ok
            if (!ok) {
                testTts = null
                return@init
            }
            val settings = NotifReaderSettingsBridge.settingsFlow.value
            tts.speak(text, "test", settings)
        }
    }

    actual fun stopReading() {
        NotifReaderService.stopReading()
    }
}

actual suspend fun loadNotifReaderApps(): List<NotifReaderAppChoice> {
    val context = NotifReaderPlatform.appContextOrNull() ?: return emptyList()
    val pm = context.packageManager
    val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return withContext(Dispatchers.IO) {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(mainIntent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { ri ->
                val pkg = ri.activityInfo.packageName
                val label = ri.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                NotifReaderAppChoice(pkg, label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label }
    }
}
