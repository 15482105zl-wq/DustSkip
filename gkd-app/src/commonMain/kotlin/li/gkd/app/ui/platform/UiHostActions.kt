package li.gkd.app.ui.platform

import li.gkd.app.platform.PlatformResult

expect fun UiHost.setStatusServiceEnabled(enabled: Boolean)

/** Opens the VoiceNotify settings page. Android only; Desktop reports Unsupported. */
expect fun UiHost.openVoiceNotifySettings(): PlatformResult<Unit>
