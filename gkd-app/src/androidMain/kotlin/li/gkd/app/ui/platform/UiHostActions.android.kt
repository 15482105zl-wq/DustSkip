package li.gkd.app.ui.platform

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.pilot51.voicenotify.MainActivity
import com.pilot51.voicenotify.R as VoiceNotifyR
import com.pilot51.voicenotify.Service
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import li.gkd.app.app
import li.gkd.app.platform.PlatformResult
import li.gkd.app.platform.service.ServiceController
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.androidState
import li.gkd.app.ui.share.launchUi
import li.gkd.app.ui.theme.AppearanceState
import li.gkd.app.util.ToastUtils

/** 应用内“主题模式”算出的深浅，传给朗读子页面（VN 模块不能反向读本应用的设置）。 */
private fun resolvedDarkTheme(): Boolean {
    val systemDark =
        (app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    return AppearanceState(SettingsRepository.settings.value.enableDarkTheme, false)
        .isDark(systemDark)
}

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
            putExtra(MainActivity.EXTRA_DARK_THEME, resolvedDarkTheme())
        }
    startActivity(intent)
    return PlatformResult.Success(Unit)
}

actual fun UiHost.openVoiceNotifyAppList(): PlatformResult<Unit> {
    app.startVoiceNotifyLogging()
    val intent =
        Intent().apply {
            component =
                ComponentName(
                    packageName,
                    "com.pilot51.voicenotify.MainActivity",
                )
            putExtra(MainActivity.EXTRA_START_SCREEN, MainActivity.SCREEN_APP_LIST)
            putExtra(MainActivity.EXTRA_DARK_THEME, resolvedDarkTheme())
        }
    startActivity(intent)
    return PlatformResult.Success(Unit)
}

actual fun UiHost.sendVoiceNotifyTestNotification(): PlatformResult<Unit> {
    val context = app
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
        val intent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        startActivity(intent)
        ToastUtils.show(Res.string.voice_notify_test_need_notification.getSync())
        return PlatformResult.Success(Unit)
    }
    if (
        !NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
    ) {
        // 没开通知使用权时 VoiceNotify 的 Service 根本收不到这条通知，
        // 试听注定不读：别发通知，先去授权页，Toast 明说。
        openNotificationListenerSettings()
        ToastUtils.show(Res.string.voice_notify_test_need_listener.getSync())
        return PlatformResult.Success(Unit)
    }
    // 和 VoiceNotify 自己的试听行同一条通知：5 秒后发到 "test" 频道，
    // Service 靠频道认出它是测试通知，绕过自静音直接朗读。
    CoroutineScope(Dispatchers.IO).launch {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val intent = Intent(context, MainActivity::class.java)
        delay(5.seconds)
        val id = "test"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            var channel = notificationManager.getNotificationChannel(id)
            if (channel == null) {
                channel =
                    NotificationChannel(
                        id,
                        context.getString(VoiceNotifyR.string.test),
                        NotificationManager.IMPORTANCE_LOW,
                    )
                channel.description =
                    context.getString(VoiceNotifyR.string.notification_channel_desc)
                notificationManager.createNotificationChannel(channel)
            }
        }
        val flags =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
        val pi = PendingIntent.getActivity(context, 0, intent, flags)
        val content = context.getString(VoiceNotifyR.string.test_content_text)
        val builder =
            NotificationCompat.Builder(context, id)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setSmallIcon(VoiceNotifyR.drawable.ic_notification)
                .setTicker(context.getString(VoiceNotifyR.string.test_ticker))
                .setSubText(context.getString(VoiceNotifyR.string.test_subtext))
                .setContentTitle(context.getString(VoiceNotifyR.string.test_content_title))
                .setContentText(content)
                .setContentInfo(context.getString(VoiceNotifyR.string.test_content_info))
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .setBigContentTitle(
                            context.getString(VoiceNotifyR.string.test_big_content_title),
                        )
                        .setSummaryText(
                            context.getString(VoiceNotifyR.string.test_big_content_summary),
                        )
                        .bigText(content),
                )
        notificationManager.notify(0, builder.build())
    }
    ToastUtils.show(Res.string.voice_notify_test_sent_toast.getSync())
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
