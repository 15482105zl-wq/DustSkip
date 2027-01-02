package li.gkd.app.ui.settings

import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.calldnd.CallDndShizukuClient
import li.gkd.app.platform.PlatformResult

actual fun callDndShizukuStatus(): CallDndShizukuStatus = CallDndShizukuClient.status()

actual suspend fun callDndRequestShizukuAuthorization(): CallDndShizukuStatus =
    CallDndShizukuClient.requestAuthorization()

actual fun callDndOpenShizuku(): Boolean = CallDndShizukuClient.openShizuku()

actual fun callDndStateFlow(): StateFlow<CallDndUiSnapshot> = CallDndController.snapshot

actual suspend fun callDndTurnOn(): CallDndActionResult = CallDndController.turnOn()

actual suspend fun callDndRestore(): CallDndActionResult = CallDndController.restore()

actual fun callDndSetSimSelection(selection: CallDndSimSelection) =
    CallDndController.setSimSelection(selection)

actual fun callDndSetSimSlots(slots: List<Int>) =
    CallDndController.setSimSlots(slots)

actual suspend fun callDndForceClearPendingRestore(): Boolean =
    CallDndController.forceClearPendingRestore()

actual suspend fun callDndConfirmRestoreByDialTest(): Boolean =
    CallDndController.confirmRestoreByDialTest()

actual fun callDndSetAutoOff(autoOff: CallDndAutoOff) = CallDndController.setAutoOff(autoOff)

actual fun callDndMarkFirstConfirmSeen() = CallDndController.markFirstConfirmSeen()

actual fun callDndCheckExpiredOnOpen() = CallDndController.checkExpiredOnOpen()

actual fun callDndOpenExactAlarmSettings(): Boolean =
    CallDndController.openExactAlarmSettings()

actual fun callDndOpenNotificationSettings(): PlatformResult<Boolean> =
    PlatformResult.Success(CallDndController.openNotificationSettings())
