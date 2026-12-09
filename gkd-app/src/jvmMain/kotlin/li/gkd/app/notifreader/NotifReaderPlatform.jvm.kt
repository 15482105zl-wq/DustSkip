package li.gkd.app.notifreader

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * NotifReaderPlatform 的 JVM（Desktop）实现：Desktop 不做通知朗读，全部空操作。
 */
actual object NotifReaderPlatform {
    private val _access = MutableStateFlow(false)
    actual val listenerAccessGranted: StateFlow<Boolean> = _access

    actual fun refreshAccess() {}

    actual fun openListenerSettings() {}

    actual fun stopReading() {}
}

actual suspend fun loadNotifReaderApps(): List<NotifReaderAppChoice> = emptyList()
