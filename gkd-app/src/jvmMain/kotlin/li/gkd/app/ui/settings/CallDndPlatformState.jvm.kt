package li.gkd.app.ui.settings

actual fun callDndShizukuStatus(): CallDndShizukuStatus = CallDndShizukuStatus.Unsupported

actual suspend fun callDndRequestShizukuAuthorization(): CallDndShizukuStatus =
    CallDndShizukuStatus.Unsupported

actual suspend fun callDndRunProbe(): String =
    throw UnsupportedOperationException("Call do-not-disturb is not available on desktop")

actual fun callDndOpenShizuku(): Boolean = false
