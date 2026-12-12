package li.gkd.app.ui.settings

import kotlinx.coroutines.flow.StateFlow
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.calldnd.CallDndShizukuClient

actual fun callDndShizukuStatus(): CallDndShizukuStatus = CallDndShizukuClient.status()

actual suspend fun callDndRequestShizukuAuthorization(): CallDndShizukuStatus =
    CallDndShizukuClient.requestAuthorization()

actual fun callDndOpenShizuku(): Boolean = CallDndShizukuClient.openShizuku()

actual fun callDndStateFlow(): StateFlow<CallDndUiSnapshot> = CallDndController.snapshot

actual suspend fun callDndTurnOn(): CallDndActionResult = CallDndController.turnOn()

actual suspend fun callDndRestore(): CallDndActionResult = CallDndController.restore()

actual fun callDndSetMode(mode: CallDndMode) = CallDndController.setMode(mode)

actual fun callDndSetSimSelection(selection: CallDndSimSelection) =
    CallDndController.setSimSelection(selection)

actual fun callDndSetAutoOff(autoOff: CallDndAutoOff) = CallDndController.setAutoOff(autoOff)

actual fun callDndMarkFirstConfirmSeen() = CallDndController.markFirstConfirmSeen()

actual fun callDndCheckExpiredOnOpen() = CallDndController.checkExpiredOnOpen()

actual fun callDndOpenExactAlarmSettings(): Boolean =
    CallDndController.openExactAlarmSettings()
