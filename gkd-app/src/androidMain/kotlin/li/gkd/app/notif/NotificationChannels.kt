package li.gkd.app.notif

import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.app.NotificationManagerCompat
import li.gkd.app.META
import li.gkd.app.app
import li.gkd.app.resources.*
import org.jetbrains.compose.resources.StringResource

enum class AppNotificationChannel(
    val id: String,
    private val labelRes: StringResource? = null,
    val description: String? = null,
    val importance: Int = NotificationManager.IMPORTANCE_LOW,
) {
    Service(id = "0"),
    Snapshot(id = "1", labelRes = Res.string.snapshot_notification_channel),
    CallDnd(
        id = "2",
        labelRes = Res.string.call_dnd_channel_name,
        importance = NotificationManager.IMPORTANCE_DEFAULT,
    );

    val displayName: String
        get() = labelRes?.getSync() ?: META.appName
}

object NotificationChannels {
    fun initialize() {
        val manager = NotificationManagerCompat.from(app)
        val channelIds = AppNotificationChannel.entries.mapTo(mutableSetOf()) { it.id }

        manager.notificationChannels
            .filter { it.id !in channelIds }
            .forEach { manager.deleteNotificationChannel(it.id) }

        manager.createNotificationChannels(
            AppNotificationChannel.entries.map { spec ->
                NotificationChannel(
                        spec.id,
                        spec.displayName,
                        spec.importance,
                    )
                    .apply {
                        description =
                            spec.description
                                ?: if (spec == AppNotificationChannel.CallDnd) {
                                    Res.string.call_dnd_channel_desc.getSync()
                                } else {
                                    null
                                }
                    }
            },
        )
    }
}
