package li.gkd.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import java.io.File
import kotlinx.coroutines.launch
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.crash.CrashDisplayActivity
import li.gkd.app.crash.CrashPending
import li.gkd.app.development.DesktopProfileExport
import li.gkd.app.permission.PermissionRequests
import li.gkd.app.permission.PermissionStates
import li.gkd.app.platform.PlatformResult
import li.gkd.app.platform.lifecycle.onCreated
import li.gkd.app.platform.lifecycle.useLogLifecycle
import li.gkd.app.platform.lifecycle.useMainActivityLifecycle
import li.gkd.app.resources.*
import li.gkd.app.service.StatusService
import li.gkd.app.settings.SettingsRepository.settings
import li.gkd.app.storage.appStorage
import li.gkd.app.storage.saveToDownloads
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.androidState
import li.gkd.app.ui.app.AppRoot
import li.gkd.app.ui.component.LocalTopBarWindowInsets
import li.gkd.app.ui.createMainViewModel
import li.gkd.app.ui.share.ActivityImeController
import li.gkd.app.ui.share.ActivityResultRequests
import li.gkd.app.ui.theme.installThemedSplashScreen
import li.gkd.app.util.AndroidTarget
import li.gkd.app.util.ToastUtils
import li.gkd.app.util.mapState
import li.gkd.app.util.tryStartActivity
import org.jetbrains.compose.resources.getString

class MainActivity : ComponentActivity() {
    val mainVm by
        viewModels<MainViewModel> {
            androidx.lifecycle.viewmodel.viewModelFactory {
                initializer { createMainViewModel() }
            }
        }
    val imeController = ActivityImeController(this)
    private val activityResultHost = ActivityResultRequests.Host(this)
    private val permissionRequestHost = PermissionRequests.Host(this)

    init {
        useMainActivityLifecycle()
        useLogLifecycle()
        onCreated {
            lifecycleScope.launch {
                settings
                    .mapState(lifecycleScope) { s -> s.excludeFromRecents }
                    .collect {
                        app.activityManager.appTasks.forEach { task ->
                            task.setExcludeFromRecents(it)
                        }
                    }
            }
        }
    }

    fun shareFile(file: File, title: String) {
        val uri =
            FileProvider.getUriForFile(
                app,
                "${app.packageName}.provider",
                file,
            )
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_STREAM, uri)
                type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        tryStartActivity(Intent.createChooser(intent, title))
    }

    suspend fun saveFileToDownloads(file: File): PlatformResult<Boolean> {
        if (
            !mainVm.androidState.permissionRequests.ensurePermissions(
                PermissionStates.writeExternalStorage,
            )
        ) {
            return PlatformResult.Success(false)
        }
        val result = saveToDownloads(file)
        if (result !is PlatformResult.Success) {
            ToastUtils.show(getString(Res.string.platform_action_unsupported))
            return PlatformResult.Unsupported
        }
        val savedName = result.value
        ToastUtils.show(getString(Res.string.file_saved_to_downloads, savedName))
        return PlatformResult.Success(true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 上次崩溃未确认：先看崩溃页，点继续进入应用才进主界面。
        if (
            !intent.getBooleanExtra(CrashPending.EXTRA_BYPASS, false) &&
                CrashPending.hasPending(this)
        ) {
            startActivity(Intent(this, CrashDisplayActivity::class.java))
            finish()
            return
        }
        installThemedSplashScreen()
        enableEdgeToEdge()
        fixTransparentNavigationBar()
        super.onCreate(savedInstanceState)
        // DustSkip：上传功能已撤掉，删掉以前保存的 GitHub Cookie，不再留存。
        appStorage().privateStore.resolve("github_cookie.txt").takeIf { it.exists() }?.delete()
        activityResultHost.bind(mainVm.androidState.activityResults)
        permissionRequestHost.bind(mainVm.androidState.permissionRequests)
        mainVm.registerCurrent()
        addOnNewIntentListener {
            if (!DesktopProfileExport.handle(this@MainActivity, it))
                mainVm.androidState.handleIntent(it)
            MainActivityIntents.consume(this)
        }
        StatusService.autoStart()
        CallDndController.checkExpiredOnOpen()
        setContent {
            // Keep app bars stable when fullscreen hides system bars, while following window
            // changes.
            val topBarWindowInsets =
                WindowInsets.systemBarsIgnoringVisibility
                    .union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
            CompositionLocalProvider(
                LocalTopBarWindowInsets provides topBarWindowInsets,
                // 朗读设置页用 rememberLauncherForActivityResult 申请通知权限，
                // 宿主必须显式提供，否则进设置页就崩。
                LocalActivityResultRegistryOwner provides this@MainActivity,
            ) {
                AppRoot()
            }
            LaunchedEffect(Unit) {
                MainActivityIntents.pending(intent)?.let {
                    if (!DesktopProfileExport.handle(this@MainActivity, it))
                        mainVm.androidState.handleIntent(it)
                    MainActivityIntents.consume(this@MainActivity)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Returning to the foreground (including from system
        // settings after fixing a permission): refresh the
        // call-DND banner state and restore immediately if the
        // auto-off deadline passed while away. Force-stop
        // recovery also lands here via the next launch.
        try {
            CallDndController.checkExpiredOnOpen()
        } catch (t: Throwable) {
            android.util.Log.e("MainActivity", "callDnd check failed", t)
        }
        // DustSkip：切回前台查更新（冷启动打开也算），每天最多查一次，
        // 查到新版直接弹；应用常驻后台时靠这个，不靠进程初始化
        try {
            mainVm.updateStatus?.checkUpdate()
        } catch (t: Throwable) {
            android.util.Log.e("MainActivity", "checkUpdate failed", t)
        }
        // 打开/切回前台走 ensureListenerConnected（经
        // requestSpeakRebind）：探活真实绑定、清残留标记、走完整
        // 恢复梯（重绑→核验→切换组件），治重启后服务一直卡在启动中。
        try {
            li.gkd.app.ui.platform.requestSpeakRebind()
        } catch (t: Throwable) {
            android.util.Log.e("MainActivity", "requestSpeakRebind failed", t)
        }
    }

    private fun fixTransparentNavigationBar() {
        // 修复在浅色主题下导航栏背景不透明的问题
        if (AndroidTarget.Q) {
            window.isNavigationBarContrastEnforced = false
        } else {
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
        }
    }
}

private object MainActivityIntents {
    private val consumed = Intent()

    fun pending(intent: Intent?): Intent? = intent?.takeUnless { it === consumed }

    fun consume(activity: MainActivity) {
        activity.intent = consumed
    }
}
