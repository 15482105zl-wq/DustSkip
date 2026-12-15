package li.gkd.app

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.Application
import android.app.KeyguardManager
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process.killProcess
import android.os.Process.myPid
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import li.gkd.app.app.AppInfoRepository
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.crash.CrashMetadata
import li.gkd.app.crash.CrashRecorder
import li.gkd.app.crash.CrashRestartGuard
import li.gkd.app.crash.FileCrashStorage
import li.gkd.app.data.AndroidLogMetadata
import li.gkd.app.data.appinfo.PackageAppCatalog
import li.gkd.app.logging.LogUtils
import li.gkd.app.matching.input.initMatchingRuleObservers
import li.gkd.app.matching.input.initScreenEvents
import li.gkd.app.notif.NotificationChannels
import li.gkd.app.platform.lifecycle.MainActivityVisibility
import li.gkd.app.platform.lifecycle.RuntimeStateSynchronizer
import li.gkd.app.platform.overlay.KeepAliveOverlayCoordinator
import li.gkd.app.priv.PrivilegeOwnerLifecycle
import li.gkd.app.priv.gkdPrivilegeUiConfig
import li.gkd.app.priv.initPrivilege
import li.gkd.app.priv.requestPrivilegeRecovery
import li.gkd.app.service.clearDebugSubscription
import li.gkd.app.settings.syncSystemLanguage
import li.gkd.app.subscription.SubscriptionDefaults
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.app.subscription.observeSubscriptionUpdateInterval
import li.gkd.app.util.AndroidStorage
import li.gkd.app.util.AndroidTarget
import li.gkd.app.util.AndroidToastUtils
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.launchLogged
import li.gkd.db.Db
import li.gkd.db.initialize
import org.lsposed.hiddenapibypass.HiddenApiBypass
import priv.kit.ui.PrivilegeUi
import com.pilot51.voicenotify.VNApplication
import com.pilot51.voicenotify.prefs.db.SelfMute
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

val appScope by lazy { MainScope() }

private lateinit var innerApp: App
val app: App
    get() = innerApp

// https://github.com/android-cs/16/blob/main/packages/SettingsLib/src/com/android/settingslib/accessibility/AccessibilityUtils.java#L41
private const val ENABLED_ACCESSIBILITY_SERVICES_SEPARATOR = ':'

class App : Application() {
    companion object {
        const val START_WAIT_TIME = 3000L
    }

    init {
        innerApp = this
    }

    val applicationInfoWithMetadata: ApplicationInfo by lazy {
        packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
    }

    val notificationSmallIcon: Int by lazy {
        getMetaInt("notificationSmallIcon")
    }

    val splashScreenLightTheme: Int by lazy {
        getMetaInt("splashScreenLightTheme")
    }

    val splashScreenNightTheme: Int by lazy {
        getMetaInt("splashScreenNightTheme")
    }

    fun getMetaString(key: String): String {
        return applicationInfoWithMetadata.metaData?.getString(key)
            ?: error("Missing meta-data: $key")
    }

    fun getMetaInt(key: String): Int {
        val resourceId = applicationInfoWithMetadata.metaData?.getInt(key) ?: 0
        check(resourceId != 0) { "Missing resource meta-data: $key" }
        return resourceId
    }

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        installCrashHandler()
        if (AndroidTarget.P) {
            HiddenApiBypass.addHiddenApiExemptions("L")
        }
    }

    fun registerObserver(
        uri: Uri,
        observer: ContentObserver,
    ) {
        contentResolver.registerContentObserver(uri, false, observer)
    }

    fun unregisterObserver(observer: ContentObserver) {
        contentResolver.unregisterContentObserver(observer)
    }

    fun getSecureString(name: String): String? = Settings.Secure.getString(contentResolver, name)

    fun putSecureString(name: String, value: String?): Boolean {
        return Settings.Secure.putString(contentResolver, name, value)
    }

    fun putSecureInt(name: String, value: Int): Boolean {
        return Settings.Secure.putInt(contentResolver, name, value)
    }

    fun getSecureA11yServices(): MutableSet<ComponentName> {
        val value = getSecureString(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        if (value.isNullOrEmpty()) return mutableSetOf()
        return value
            .split(
                ENABLED_ACCESSIBILITY_SERVICES_SEPARATOR,
            )
            .mapNotNull { ComponentName.unflattenFromString(it) }
            .toHashSet()
    }

    fun putSecureA11yServices(services: Set<ComponentName>): Boolean =
        putSecureString(
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            services.joinToString(ENABLED_ACCESSIBILITY_SERVICES_SEPARATOR.toString()) {
                it.flattenToShortString()
            },
        )

    fun resolveAppId(intent: Intent): String? {
        return intent.resolveActivity(packageManager)?.packageName
    }

    fun getPkgInfo(appId: String): PackageInfo? =
        try {
            packageManager.getPackageInfo(appId, PackageAppCatalog.packageFlags)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

    fun resolveAppId(action: String, category: String? = null): String? {
        val intent = Intent(action)
        if (category != null) {
            intent.addCategory(category)
        }
        return resolveAppId(intent)
    }

    fun startLaunchActivity() {
        val intent = packageManager.getLaunchIntentForPackage(META.appId)!!
        intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TASK,
        )
        startActivity(intent)
    }

    fun checkGrantedPermission(permission: String) =
        ContextCompat.checkSelfPermission(
            this,
            permission,
        ) == PackageManager.PERMISSION_GRANTED

    val startTime = System.currentTimeMillis()
    var justStarted: Boolean = true
        get() {
            if (field) {
                field = System.currentTimeMillis() - startTime < START_WAIT_TIME
            }
            return field
        }

    val activityManager by lazy { app.getSystemService(ACTIVITY_SERVICE) as ActivityManager }
    val appOpsManager by lazy { app.getSystemService(APP_OPS_SERVICE) as AppOpsManager }
    val inputMethodManager by lazy {
        app.getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
    }
    val inputManager by lazy { app.getSystemService(INPUT_SERVICE) as InputManager }
    val mediaProjectionManager by lazy {
        getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }
    val windowManager by lazy { app.getSystemService(WINDOW_SERVICE) as WindowManager }
    val displayManager by lazy { app.getSystemService(DISPLAY_SERVICE) as DisplayManager }
    val keyguardManager by lazy { app.getSystemService(KEYGUARD_SERVICE) as KeyguardManager }
    val clipboardManager by lazy { app.getSystemService(CLIPBOARD_SERVICE) as ClipboardManager }
    val powerManager by lazy { getSystemService(POWER_SERVICE) as PowerManager }
    val a11yManager by lazy { getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager }
    val launcherApps by lazy { getSystemService(LAUNCHER_APPS_SERVICE) as LauncherApps }

    val compatDisplay: Display
        get() =
            if (AndroidTarget.R) {
                displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            } else {
                @Suppress("DEPRECATION") windowManager.defaultDisplay
            }

    override fun onCreate() {
        super.onCreate()
        // 朗读模块的 appContext 必须在任何朗读代码被触发前赋值：
        // initializeRuntimeComponents 里注入应用来源会连带初始化朗读仓库，
        // 它读 lateinit appContext，晚赋值会启动闪退。
        VNApplication.appContext = applicationContext
        AndroidStorage.initialize()
        syncSystemLanguage()
        AndroidToastUtils.init()
        Db.initialize(this, AndroidStorage.storage.database.absolutePath)
        AppInfoRepository.initialize()
        LogUtils.i()
        initializeRuntimeComponents()
        initVoiceNotify()
    }

    private fun installCrashHandler() {
        val recorder =
            CrashRecorder(
                CrashMetadata(
                    AndroidLogMetadata.deviceDescription,
                    Build.VERSION.SDK_INT,
                    Build.VERSION.RELEASE,
                    META.versionCode,
                    META.versionName,
                ),
            ) { record ->
                // Do not depend on storage migration or application initialization here.
                listOf<() -> java.io.File?>(
                        { filesDir.resolve("crash") },
                        { filesDir.resolve("crash/temp") },
                        { getExternalFilesDir(null)?.resolve("crash-export") },
                    )
                    .forEach { directory ->
                        try {
                            directory()?.let { FileCrashStorage.save(record, it) }
                        } catch (failure: Exception) {
                            Log.e("GKD", "Cannot save crash report", failure)
                        }
                    }
            }
        val restartGuard = CrashRestartGuard(filesDir.resolve("crash-restart-history"))
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            recorder.record(t, e)
            val allowRestart =
                try {
                    restartGuard.recordCrash(System.currentTimeMillis())
                } catch (failure: Exception) {
                    Log.e(
                        "GKD",
                        "Cannot persist crash restart history; automatic restart disabled",
                        failure,
                    )
                    false
                }
            if (!allowRestart) {
                PrivilegeOwnerLifecycle.blockCrashRestart()
                Log.e("GKD", "Automatic restart disabled for this crash")
            }
            ToastUtils.show(e.message ?: e.toString())
            LogUtils.e("UncaughtExceptionHandler", t, e)
            appScope.launchLogged(Dispatchers.IO) {
                try {
                    delay(1500.milliseconds)
                    if (allowRestart && MainActivityVisibility.isVisible) {
                        startLaunchActivity()
                        PrivilegeOwnerLifecycle.prepareAppRestart()
                    }
                } finally {
                    try {
                        withContext(NonCancellable + Dispatchers.IO) { LogUtils.close() }
                    } finally {
                        killProcess(myPid())
                    }
                }
            }
        }
    }

    // VoiceNotify (gkd-voicenotify) runs inside this app, so its Application
    // subclass is never instantiated: hand it our context.
    private fun initVoiceNotify() {
        // 只在库里还没有自己这条记录时才写入，用户之后手动改过的开关不会被覆盖。
        SelfMute.muteAppIfAbsent(
            packageName,
            applicationInfo.loadLabel(packageManager).toString(),
        )
    }

    private val vnLogStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    fun startVoiceNotifyLogging() {
        if (!vnLogStarted.compareAndSet(false, true)) return
        CoroutineScope(Dispatchers.IO).launch {
            val dir = withTimeoutOrNull(2.seconds) { getExternalFilesDir(null) } ?: return@launch
            try {
                dir.mkdirs()
                val logFile = File(dir, "debug.log")
                val process =
                    Runtime.getRuntime().run {
                        exec("logcat -c")
                        exec("logcat")
                    }
                val reader = BufferedReader(InputStreamReader(process.inputStream))
                FileOutputStream(logFile, true).use { outStream ->
                    var n = 0
                    try {
                        reader.forEachLine {
                            outStream.write("$it\n".toByteArray())
                            if (++n % 200 == 0) limitVoiceNotifyLogFile(logFile)
                        }
                    } catch (e: IOException) {
                        e.printStackTrace()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun limitVoiceNotifyLogFile(logFile: File) {
        try {
            if (!logFile.exists() || logFile.length() < 1_000_000L) return
            RandomAccessFile(logFile, "rw").use { raf ->
                raf.seek(raf.length() - 1_000_000L)
                while (raf.readByte().toInt().toChar() != '\n') {
                    if (raf.filePointer >= raf.length()) break
                }
                val remainingSize = raf.length() - raf.filePointer
                val buffer = ByteArray(remainingSize.toInt())
                raf.readFully(buffer)
                raf.seek(0)
                raf.write(buffer)
                raf.setLength(buffer.size.toLong())
            }
        } catch (e: Exception) {
            // Ignore since printing to log may cause an infinite loop
        }
    }

    private fun initializeRuntimeComponents() {
        KeepAliveOverlayCoordinator.initialize()
        NotificationChannels.initialize()
        CallDndController.initialize()
        PackageAppCatalog.initialize()
        // 朗读应用列表读同一份应用目录快照（朗读模块不能反向依赖本模块，
        // 由这里注入）：等快照加载完，过滤已卸载和其他用户的应用。
        com.pilot51.voicenotify.prefs.db.AppSourceRegistry.install(
            object : com.pilot51.voicenotify.prefs.db.AppSource {
                override suspend fun loadApps() =
                    AppInfoRepository.snapshots.first().let { snapshot ->
                        snapshot.inventory.apps
                            .filter { !it.hidden && it.userId == snapshot.inventory.userId }
                            .map {
                                com.pilot51.voicenotify.prefs.db.ExternalApp(it.id, it.name)
                            }
                            .ifEmpty { null }
                    }

                override val changes: kotlinx.coroutines.flow.Flow<Unit> =
                    AppInfoRepository.snapshots.map { }

                override fun requestRefresh() {
                    AppInfoRepository.requestRefresh()
                }
            }
        )
        initMatchingRuleObservers()
        initScreenEvents()
        initPrivilege()
        appScope.launchLogged(Dispatchers.IO) {
            PrivilegeUi.prepareExternalShellScript(gkdPrivilegeUiConfig.manualShellScriptPath)
        }
        requestPrivilegeRecovery()
        appScope.launchLogged(Dispatchers.IO) {
            SubscriptionRepository.initialize(SubscriptionDefaults.fromResources())
            clearDebugSubscription()
        }
        // 订阅后台更新：跟随更新频率设置自动同步，不用打开应用。
        appScope.observeSubscriptionUpdateInterval(this)
        RuntimeStateSynchronizer.requestSync()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncSystemLanguage()
    }
}
