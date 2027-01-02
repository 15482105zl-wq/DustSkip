package li.gkd.app.ui.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.platform.PlatformResult

actual fun callDndShizukuStatus(): CallDndShizukuStatus = CallDndShizukuStatus.Unsupported

actual suspend fun callDndRequestShizukuAuthorization(): CallDndShizukuStatus =
    CallDndShizukuStatus.Unsupported

actual fun callDndOpenShizuku(): Boolean = false

private val unsupportedSnapshot =
    MutableStateFlow(CallDndUiSnapshot(state = CallDndFeatureState.Unsupported))

actual fun callDndStateFlow(): StateFlow<CallDndUiSnapshot> = unsupportedSnapshot

actual suspend fun callDndTurnOn(): CallDndActionResult =
    CallDndActionResult(false, CallDndActionError.Unsupported)

actual suspend fun callDndRestore(): CallDndActionResult =
    CallDndActionResult(false, CallDndActionError.Unsupported)

actual fun callDndSetSimSelection(selection: CallDndSimSelection) = Unit

actual fun callDndSetSimSlots(slots: List<Int>) = Unit

actual suspend fun callDndForceClearPendingRestore(): Boolean = false

actual suspend fun callDndConfirmRestoreByDialTest(): Boolean = false

actual fun callDndSetAutoOff(autoOff: CallDndAutoOff) = Unit

actual fun callDndMarkFirstConfirmSeen() = Unit

actual fun callDndCheckExpiredOnOpen() = Unit

actual fun callDndOpenExactAlarmSettings(): Boolean = false

actual fun callDndOpenNotificationSettings(): PlatformResult<Boolean> =
    PlatformResult.Unsupported
