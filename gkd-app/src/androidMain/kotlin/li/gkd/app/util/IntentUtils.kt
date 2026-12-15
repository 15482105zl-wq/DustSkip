package li.gkd.app.util

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.core.net.toUri
import kotlin.reflect.KClass
import li.gkd.app.META
import li.gkd.app.app
import li.gkd.app.logging.LogUtils
import li.gkd.app.platform.lifecycle.MainActivityVisibility
import li.gkd.app.resources.*
import li.gkd.app.service.A11yService
import li.songe.codeorigin.CallSite

object IntentUtils {
    fun openWeChatScanner() {
        val intent =
            app.packageManager.getLaunchIntentForPackage("com.tencent.mm")?.apply {
                putExtra("LauncherUI.From.Scaner.Shortcut", true)
            }
        if (intent == null) {
            ToastUtils.show(Res.string.wechat_unavailable.getSync())
            return
        }
        app.tryStartActivity(intent)
    }

    fun openA11ySettings() {
        // Same Settings deep-link mechanism VoiceNotify uses for the
        // notification-listener page: the ":settings:show_fragment_args" /
        // ":settings:fragment_args_key" extras ask Settings to scroll straight
        // to our accessibility service row. Unverified on the accessibility
        // page: if the system ignores the extras it just shows the plain list,
        // which is no worse than before.
        val intent =
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                val serviceId = A11yService.standardComponent.flattenToShortString()
                val args = Bundle().apply { putString(":settings:fragment_args_key", serviceId) }
                putExtra(":settings:show_fragment_args", args)
            }
        app.tryStartActivity(intent)
    }

    fun openAppDetailsSettings() {
        val intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = "package:${app.packageName}".toUri()
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        app.tryStartActivity(intent)
    }

    fun <T : Service> stopService(clazz: KClass<T>) {
        val intent = Intent(app, clazz.java)
        app.stopService(intent)
    }

    /**
     * 发出前台服务启动请求，返回是否真的发出了。
     * 这里不设通知权限门、也不设 specialUse 门：通知被拒只是通知栏不显示，
     * 保活照样要启动；specialUse 受限由 NotificationDispatcher 在服务内
     * startForeground 前兜底（打日志并 stopSelf），不在发出前重复拦截。
     * 全仓调用方只有 StatusService。
     */
    fun <T : Service> startForegroundService(
        clazz: KClass<T>,
        @CallSite loc: String = "",
        configure: Intent.() -> Unit = {},
    ): Boolean {
        val intent = Intent(app, clazz.java).apply(configure)
        LogUtils.i("startForegroundService issuing -> ${clazz.java.name}")
        return try {
            app.startForegroundService(intent)
            LogUtils.i("startForegroundService issued -> ${clazz.java.name}")
            true
        } catch (e: Throwable) {
            LogUtils.e(e, loc = loc)
            val prefix = if (MainActivityVisibility.isVisible) "" else "${META.appName}: "
            ToastUtils.show(
                Res.string.service_launch_failed.getSync(prefix, e.message),
                forced = true,
                loc = loc,
            )
            false
        }
    }
}
