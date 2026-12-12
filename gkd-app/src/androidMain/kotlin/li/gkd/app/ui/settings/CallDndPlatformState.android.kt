package li.gkd.app.ui.settings

import li.gkd.app.calldnd.CallDndShizukuClient

actual fun callDndShizukuStatus(): CallDndShizukuStatus = CallDndShizukuClient.status()

actual suspend fun callDndRequestShizukuAuthorization(): CallDndShizukuStatus =
    CallDndShizukuClient.requestAuthorization()

actual suspend fun callDndRunProbe(): String = CallDndShizukuClient.runProbe()

actual fun callDndOpenShizuku(): Boolean = CallDndShizukuClient.openShizuku()
