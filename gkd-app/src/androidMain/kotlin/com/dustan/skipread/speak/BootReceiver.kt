package com.dustan.skipread.speak

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * After a reboot (or an app update) ask the system to rebind the
 * notification listener, so DustSkip works again without being opened.
 * The system normally rebinds on its own; this is a nudge for devices
 * that are slow to do so. The 通知栏开关 notification is restored at
 * the same time when its switch is on.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            // Not a bare requestRebind: probe, rebind, verify,
            // and toggle the component if the binding stays dead
            // (the update case that left the listener deaf).
            runCatching { SpeakService.ensureListenerConnected(context) }
            // Restoring the switch notification must never break
            // the boot / update path.
            runCatching { NotificationSwitch.refresh(context) }
        }
    }
}

/**
 * 通知栏开关：an ongoing notification in the notification shade, so
 * the user can pause or resume reading without opening the app.
 * Posted as SpeakService's foreground-service notification (the way
 * Voice Notify and DustSkip do it), because the system guarantees
 * foreground notifications are shown, while a plain ongoing
 * notification gets hidden on vivo. If the listener service is not
 * running yet, or the system refuses the foreground start, it falls
 * back to a plain notification and upgrades on the next refresh
 * (listener connected, app opened, switch toggled). Silent, no
 * vibration, nothing shown on the lock screen. Tapping it opens the
 * app; its one button flips the master switch. DustSkip's own
 * notifications are never read aloud (SpeakService skips its own
 * package), so this one cannot speak itself.
 */
object NotificationSwitch {
    private const val OLD_CHANNEL_ID = "dustskip_switch"
    private const val CHANNEL_ID = "dustskip_switch_v2"
    const val NOTIFICATION_ID = 1009
    const val ACTION_TOGGLE = "com.dustan.skipread.TOGGLE_MASTER"

    /** Android 13+ needs the runtime permission; older versions do not. */
    fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    /**
     * Whether the switch notification is really in the shade:
     * switch on, permission granted, channel not blocked by the
     * user, and the notification actually posted. The settings
     * row shows this truth instead of the saved preference alone.
     */
    fun isActuallyShowing(context: Context): Boolean {
        if (!Prefs.notificationSwitch(context)) return false
        if (!hasPermission(context)) return false
        return try {
            val manager =
                context.getSystemService(NotificationManager::class.java)
                    ?: return false
            val channel = manager.getNotificationChannel(CHANNEL_ID)
            if (channel != null &&
                channel.importance == NotificationManager.IMPORTANCE_NONE
            ) {
                return false
            }
            manager.activeNotifications.any { it.id == NOTIFICATION_ID }
        } catch (e: Exception) {
            false
        }
    }

    /** Show or remove to match the saved switch and master state. */
    fun refresh(context: Context) {
        val service = SpeakService.instance
        // True state: foreground only when the listener is really
        // connected, not merely created. A created-but-dead
        // instance falls back to a plain notification and upgrades
        // on reconnect.
        val connected = SpeakService.isConnected && service != null
        when (Logic.notificationSwitchMode(
            Prefs.notificationSwitch(context), connected
        )) {
            Logic.NotificationSwitchMode.FOREGROUND -> {
                // Refused (background-start limits, OEM quirk): fall
                // back to a plain notification, never crash.
                if (service == null || !service.startSwitchForeground()) {
                    postPlain(context)
                }
            }
            Logic.NotificationSwitchMode.PLAIN -> postPlain(context)
            Logic.NotificationSwitchMode.CANCEL -> cancel(context)
        }
    }

    fun cancel(context: Context) {
        try {
            SpeakService.instance?.stopSwitchForeground()
        } catch (e: Exception) {
            // Not in foreground; cancelling below still applies.
        }
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager?.cancel(NOTIFICATION_ID)
        } catch (e: Exception) {
            // Nothing to cancel; the switch state is what matters.
        }
    }

    /** Channel setup runs once per process, not on every build. */
    @Volatile
    private var channelReady = false

    /** Build the switch notification (also creates the channel and
     *  deletes the old lowest-importance one). Null on failure. */
    fun buildNotification(context: Context): android.app.Notification? {
        return try {
            val manager =
                context.getSystemService(NotificationManager::class.java)
                    ?: return null
            if (!channelReady) {
                // Low importance: shown in the shade, no sound, no
                // vibration, no heads-up. Lock screen shows nothing.
                val channel = NotificationChannel(
                    CHANNEL_ID, "通知栏开关", NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_SECRET
                }
                manager.createNotificationChannel(channel)
                // The 1.0.9 plain-notification channel is gone for good.
                if (manager.getNotificationChannel(OLD_CHANNEL_ID) != null) {
                    manager.deleteNotificationChannel(OLD_CHANNEL_ID)
                }
                channelReady = true
            }

            val (content, button) =
                Logic.notificationSwitchText(Prefs.masterEnabled(context))

            val openIntent = PendingIntent.getActivity(
                context, 0,
                Intent().setClassName(context.packageName, "li.gkd.app.MainActivity").apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val toggleIntent = PendingIntent.getBroadcast(
                context, 1,
                Intent(context, ToggleMasterReceiver::class.java)
                    .setAction(ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(notificationSmallIcon(context))
                .setContentTitle("DustSkip")
                .setContentText(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(openIntent)
                .addAction(0, button, toggleIntent)
                .build()
        } catch (e: Exception) {
            null
        }
    }

    /** Host app notification icon, injected via manifest meta-data. */
    private fun notificationSmallIcon(context: Context): Int =
        try {
            val info = context.packageManager.getApplicationInfo(
                context.packageName, PackageManager.GET_META_DATA
            )
            val icon = info.metaData?.getInt("notificationSmallIcon", 0) ?: 0
            if (icon != 0) icon else android.R.drawable.ic_dialog_info
        } catch (e: Exception) {
            android.R.drawable.ic_dialog_info
        }

    private fun postPlain(context: Context) {
        try {
            val notification = buildNotification(context) ?: return
            val manager =
                context.getSystemService(NotificationManager::class.java) ?: return
            manager.notify(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            // Permission revoked or an OEM quirk: the switch stays as
            // saved and the next refresh tries again.
        }
    }
}

/** The 通知栏开关 button: flip the master switch, stop speech at once
 *  when pausing (same as the home circle), and redraw the
 *  notification with the new wording. The home circle reads the same
 *  preference, so it is in step when the user opens the app. */
class ToggleMasterReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != NotificationSwitch.ACTION_TOGGLE) return
        val nowEnabled = !Prefs.masterEnabled(context)
        Prefs.setMasterEnabled(context, nowEnabled)
        SpeakState.onMasterChanged(nowEnabled)
        if (!nowEnabled) SpeakEngine.stopAll()
        NotificationSwitch.refresh(context)
    }
}
