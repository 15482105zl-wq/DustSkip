package li.gkd.app.notif

import android.app.Service
import kotlin.reflect.KClass
import li.gkd.app.META
import li.gkd.app.resources.*
import li.gkd.app.service.LifecycleHookService
import li.gkd.app.service.MatchDiagnosticService
import org.jetbrains.compose.resources.StringResource

enum class ForegroundNotificationKey(
    val id: Int,
    val channel: AppNotificationChannel = AppNotificationChannel.Service,
) {
    Status(id = 100),
    MatchDiagnostic(id = 109),
}

enum class PostedNotificationKey(
    val id: Int,
    val channel: AppNotificationChannel,
) {
    MatchDiagnosticSaved(id = 110, channel = AppNotificationChannel.Service),
    CallDndOngoing(id = 120, channel = AppNotificationChannel.CallDnd),
    CallDndRestore(id = 121, channel = AppNotificationChannel.CallDnd),
    CallDndResult(id = 122, channel = AppNotificationChannel.CallDnd),
    PrivilegeBootDisconnected(id = 123, channel = AppNotificationChannel.Service),
}

sealed interface AppNotificationSpec {
    val id: Int
    val channel: AppNotificationChannel
    val title: String
    val text: String?
    val uri: String?
    val ongoing: Boolean
    val autoCancel: Boolean
    val stopService: KClass<out Service>?
}

data class ForegroundNotification(
    val key: ForegroundNotificationKey,
    private val titleValue: String = "",
    private val textValue: String? = null,
    private val titleResource: StringResource? = null,
    private val textResource: StringResource? = null,
    override val uri: String? = null,
    override val stopService: KClass<out Service>? = null,
) : AppNotificationSpec {
    override val title: String
        get() = titleResource?.getSync() ?: titleValue

    override val text: String?
        get() = textResource?.getSync() ?: textValue

    override val id: Int
        get() = key.id

    override val channel: AppNotificationChannel
        get() = key.channel

    override val ongoing = true
    override val autoCancel = false

    context(service: LifecycleHookService)
    fun startForeground() = service.showForegroundNotification(this)
}

data class PostedNotification(
    val key: PostedNotificationKey,
    override val title: String,
    override val text: String? = null,
    override val uri: String? = null,
    override val ongoing: Boolean = false,
    override val autoCancel: Boolean = true,
) : AppNotificationSpec {
    override val id: Int
        get() = key.id

    override val channel: AppNotificationChannel
        get() = key.channel

    override val stopService: KClass<out Service>? = null

    fun post() {
        NotificationDispatcher.post(this)
    }
}

object NotificationCatalog {
    fun matchDiagnostic(saving: Boolean = false) =
        ForegroundNotification(
            key = ForegroundNotificationKey.MatchDiagnostic,
            titleResource =
                if (saving) Res.string.match_debug_saving else Res.string.match_debug_capturing,
            textResource = if (saving) null else Res.string.match_debug_notification_help,
            uri = "gkd://page/matching-diagnostics",
            stopService = if (saving) null else MatchDiagnosticService::class,
        )

    fun matchDiagnosticSaved() =
        PostedNotification(
            key = PostedNotificationKey.MatchDiagnosticSaved,
            title = Res.string.match_debug_saved.getSync(),
            text = Res.string.match_debug_saved_notification_help.getSync(),
            uri = "gkd://page/matching-diagnostics",
        )

    fun privilegeBootDisconnected() =
        PostedNotification(
            key = PostedNotificationKey.PrivilegeBootDisconnected,
            title = "特权服务未连接，点这里重新授权",
            uri = "gkd://page/4",
        )

    fun status(
        title: String = META.appName,
        text: String? = Res.string.a11y_running.getSync(),
        uri: String? = null,
    ) =
        ForegroundNotification(
            key = ForegroundNotificationKey.Status,
            titleValue = title,
            textValue = text,
            uri = uri,
        )
}
