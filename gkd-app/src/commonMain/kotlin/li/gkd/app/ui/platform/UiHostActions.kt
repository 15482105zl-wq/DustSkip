package li.gkd.app.ui.platform

import li.gkd.app.platform.PlatformResult

expect fun UiHost.setStatusServiceEnabled(enabled: Boolean)

/** Opens the VoiceNotify settings page. Android only; Desktop reports Unsupported. */
expect fun UiHost.openVoiceNotifySettings(): PlatformResult<Unit>

/**
 * Opens the system notification-listener settings, scrolled straight to this
 * app's VoiceNotify service row. This is VoiceNotify's own
 * PermissionHelper.notificationListenerSettingsIntent, verbatim: the
 * ":settings:show_fragment_args" / ":settings:fragment_args_key" extras
 * highlight the service when Settings opens. Android only; Desktop reports
 * Unsupported.
 */
expect fun UiHost.openNotificationListenerSettings(): PlatformResult<Unit>
