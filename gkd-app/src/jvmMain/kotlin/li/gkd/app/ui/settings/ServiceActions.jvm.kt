package li.gkd.app.ui.settings

import androidx.compose.runtime.Composable
import li.gkd.app.DesktopRuntime
import li.gkd.app.SimulatedService
import li.gkd.app.simulatedServiceRunning
import li.gkd.app.ui.platform.UiHost

actual fun UiHost.setSnapshotButtonEnabled(enabled: Boolean) =
    DesktopRuntime.requireCurrent().services.setEnabled(SimulatedService.Button, enabled)

@Composable actual fun snapshotButtonRunning() = simulatedServiceRunning(SimulatedService.Button)
