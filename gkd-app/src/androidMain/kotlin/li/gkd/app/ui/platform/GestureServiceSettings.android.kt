package li.gkd.app.ui.platform

import android.content.Intent
import android.provider.Settings
import li.gkd.app.platform.PlatformResult

actual fun UiHost.openGestureServiceSettings(): PlatformResult<Unit> {
    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    return PlatformResult.Success(Unit)
}

actual fun UiHost.animationsEnabled(): Boolean =
    Settings.Global.getFloat(
        contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) > 0f
