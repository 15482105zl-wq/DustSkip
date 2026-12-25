package li.gkd.app.ui.platform

import li.gkd.app.platform.PlatformResult

expect fun UiHost.setStatusServiceEnabled(enabled: Boolean)

/**
 * 试听一条: speaks one test sentence directly (no test notification).
 * Android only; Desktop reports Unsupported.
 */
expect fun UiHost.speakTest(): PlatformResult<Unit>

/**
 * Opens the system notification-listener settings, scrolled straight to this
 * app's reading service row. The
 * ":settings:show_fragment_args" / ":settings:fragment_args_key" extras
 * highlight the service when Settings opens. Android only; Desktop reports
 * Unsupported.
 */
expect fun UiHost.openNotificationListenerSettings(): PlatformResult<Unit>
