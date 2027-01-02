package li.gkd.app.calldnd

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import li.gkd.app.MainActivity
import li.gkd.app.app
import li.gkd.app.notif.AppNotificationChannel
import li.gkd.app.notif.PostedNotificationKey
import li.gkd.app.permission.PermissionStates
import li.gkd.app.resources.*
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.util.componentName

/**
 * Notifications for call do-not-disturb: the ongoing reminder while on
 * (with a turn-off action), the pending-restore prompt after reboot or
 * a failed restore, and the restore result.
 */
object CallDndNotifications {
    private val pendingIntentFlags
        get() = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun openFeatureIntent(requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            app,
            requestCode,
            Intent().apply {
                component = MainActivity::class.componentName
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                data = "gkd://page/call-dnd".toUri()
            },
            pendingIntentFlags,
        )

    private fun actionIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            app,
            requestCode,
            Intent(app, CallDndAutoOffReceiver::class.java).setAction(action),
            pendingIntentFlags,
        )

    @SuppressLint("MissingPermission")
    private fun post(
        key: PostedNotificationKey,
        title: String,
        text: String,
        ongoing: Boolean,
        actionLabel: String? = null,
        action: String? = null,
    ) {
        // No notification permission (or a ROM refusing the post)
        // must never crash the feature: the in-app page always
        // carries the restore exit.
        if (!runCatching {
                PermissionStates.notification.updateAndGet()
            }.getOrDefault(false)
        ) {
            return
        }
        runCatching { postChecked(key, title, text, ongoing, actionLabel, action) }
    }

    @SuppressLint("MissingPermission")
    private fun postChecked(
        key: PostedNotificationKey,
        title: String,
        text: String,
        ongoing: Boolean,
        actionLabel: String? = null,
        action: String? = null,
    ) {
        val builder =
            NotificationCompat.Builder(app, AppNotificationChannel.CallDnd.id)
                .setSmallIcon(app.notificationSmallIcon)
                .setContentTitle(title)
                .setContentText(text)
                // The honest IMS-only wording is long; expanded
                // view must show all of it, not a truncated
                // "callers cannot get through".
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openFeatureIntent(key.id))
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
        if (actionLabel != null && action != null) {
            builder.addAction(0, actionLabel, actionIntent(action, key.id))
        }
        NotificationManagerCompat.from(app).notify(key.id, builder.build())
    }

    /** Label for the recorded slots, falling back to the stored choice. */
    fun simLabel(slots: List<Int>, selection: CallDndSimSelection): String =
        when (slots.distinct().sorted()) {
            listOf(0) -> Res.string.call_dnd_sim_1.getSync()
            listOf(1) -> Res.string.call_dnd_sim_2.getSync()
            listOf(0, 1) -> Res.string.call_dnd_sim_both.getSync()
            emptyList<Int>() ->
                when (selection) {
                    CallDndSimSelection.Sim1 -> Res.string.call_dnd_sim_1.getSync()
                    CallDndSimSelection.Sim2 -> Res.string.call_dnd_sim_2.getSync()
                    CallDndSimSelection.Both -> Res.string.call_dnd_sim_both.getSync()
                }
            else ->
                slots.distinct().sorted().joinToString("、") { slot ->
                    Res.string.call_dnd_sim_number.getSync((slot + 1).toString())
                }
        }

    /**
     * Ongoing reminder. [verified] is whether the block was
     * read back confirmed: an unverified restriction must
     * not be announced as confirmed on, it asks for a test
     * call instead. No default — every caller states which.
     */
    fun showOngoing(
        autoOffAtMillis: Long?,
        simLabel: String,
        verified: Boolean,
    ) {
        post(
            key = PostedNotificationKey.CallDndOngoing,
            title = Res.string.call_dnd_notif_title.getSync(),
            text = when {
                autoOffAtMillis != null && verified ->
                    Res.string.calldnd_notif_text_auto.getSync(
                        simLabel,
                        formatTime(autoOffAtMillis),
                    )
                autoOffAtMillis != null ->
                    Res.string.calldnd_notif_text_auto_unverified
                        .getSync(
                            simLabel,
                            formatTime(autoOffAtMillis),
                        )
                verified ->
                    Res.string.calldnd_notif_text_no_auto
                        .getSync(simLabel)
                else ->
                    Res.string.calldnd_notif_text_no_auto_unverified
                        .getSync(simLabel)
            },
            ongoing = true,
            actionLabel = Res.string.call_dnd_notif_turn_off.getSync(),
            action = CallDndAutoOffReceiver.ACTION_TURN_OFF,
        )
    }

    fun cancelOngoing() {
        runCatching {
            NotificationManagerCompat.from(app)
                .cancel(PostedNotificationKey.CallDndOngoing.id)
        }
    }

    fun cancelRestorePrompt() {
        runCatching {
            NotificationManagerCompat.from(app)
                .cancel(PostedNotificationKey.CallDndRestore.id)
        }
    }

    fun showRestorePrompt(simLabel: String) {
        post(
            key = PostedNotificationKey.CallDndRestore,
            title = Res.string.call_dnd_reboot_notif_title.getSync(simLabel),
            text = Res.string.call_dnd_reboot_notif_text.getSync(simLabel),
            ongoing = false,
            actionLabel = Res.string.call_dnd_restore_again.getSync(),
            action = CallDndAutoOffReceiver.ACTION_RESTORE,
        )
    }

    fun showRestoreResult(
        success: Boolean,
        simLabel: String,
        unverified: Boolean,
    ) {
        if (success && unverified) {
            // Accepted on command success with no token to
            // confirm: say so, keep the restore-again exit,
            // never claim calls are back to normal.
            post(
                key = PostedNotificationKey.CallDndRestore,
                title = Res.string.call_dnd_title.getSync(),
                text = Res.string.calldnd_restore_unverified.getSync(),
                ongoing = false,
                actionLabel = Res.string.call_dnd_restore_again.getSync(),
                action = CallDndAutoOffReceiver.ACTION_RESTORE,
            )
        } else if (success) {
            runCatching {
                NotificationManagerCompat.from(app)
                    .cancel(PostedNotificationKey.CallDndRestore.id)
            }
            post(
                key = PostedNotificationKey.CallDndResult,
                title = Res.string.call_dnd_title.getSync(),
                text = Res.string.call_dnd_restore_success.getSync(),
                ongoing = false,
            )
        } else {
            post(
                key = PostedNotificationKey.CallDndRestore,
                title = Res.string.call_dnd_reboot_notif_title.getSync(simLabel),
                text = Res.string.call_dnd_restore_failed_notif.getSync(),
                ongoing = false,
                actionLabel = Res.string.call_dnd_restore_again.getSync(),
                action = CallDndAutoOffReceiver.ACTION_RESTORE,
            )
        }
    }

    fun formatTime(millis: Long): String {
        val now = System.currentTimeMillis()
        val sameDay =
            SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now)) ==
                SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(millis))
        val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
    }
}
