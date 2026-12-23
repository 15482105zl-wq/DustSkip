package li.gkd.app.ui.settings

import androidx.compose.runtime.Composable
import li.gkd.app.ui.platform.UiHost

expect fun UiHost.setSnapshotButtonEnabled(enabled: Boolean)

@Composable expect fun snapshotButtonRunning(): Boolean
