package li.gkd.app.ui.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.permission.AppPermission
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkTextSwitch
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.openAppDetails
import li.gkd.app.ui.platform.setStatusServiceEnabled
import li.gkd.app.ui.share.launchUi
import li.gkd.app.ui.share.launchUiAction
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * 保活引导：首页卡片点开。允许自启动、电池优化、后台隐藏、
 * 常驻通知在这里，不再散在权限页/高级/朗读设置。
 */
@Composable
fun KeepAliveGuideDialog(onDismiss: () -> Unit) {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(Res.string.keepalive_guide_title),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(Res.string.keepalive_guide_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(Res.string.keepalive_autostart),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(Res.string.keepalive_autostart_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = ::openAppDetails) {
                    Text(stringResource(Res.string.keepalive_autostart_button))
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(Res.string.keepalive_battery),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(Res.string.keepalive_battery_body),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick =
                        mainVm.scope.launchUiAction {
                            mainVm.permissions.ensurePermissions(
                                AppPermission.IgnoreBatteryOptimizations,
                            )
                        },
                ) {
                    Text(stringResource(Res.string.keepalive_battery_button))
                }
                Spacer(Modifier.height(8.dp))
                GkTextSwitch(
                    title = stringResource(Res.string.hide_from_recents),
                    subtitle = stringResource(Res.string.hide_from_recents_description),
                    checked = store.excludeFromRecents,
                    onCheckedChange = { enabled ->
                        scope.launchUi {
                            if (
                                !enabled ||
                                    mainVm.dialogRequests.confirm(
                                        title = getString(Res.string.hide_from_recents),
                                        text =
                                            getString(
                                                Res.string.hide_from_recents_description,
                                            ) +
                                                "\n\n" +
                                                getString(Res.string.hide_from_recents_warning),
                                        confirmText = getString(Res.string.action_continue),
                                    )
                            ) {
                                SettingsRepository.updateSettings {
                                    it.copy(excludeFromRecents = enabled)
                                }
                            }
                        }
                    },
                )
                GkTextSwitch(
                    title = stringResource(Res.string.persistent_notification),
                    subtitle = stringResource(Res.string.status_statistics_description),
                    checked = store.enableStatusService,
                    onCheckedChange = host::setStatusServiceEnabled,
                )
                GkTextSwitch(
                    title = stringResource(
                        Res.string.keep_alive_overlay_title,
                    ),
                    subtitle = stringResource(
                        Res.string.keep_alive_overlay_subtitle,
                    ),
                    checked = store.enableStatusOverlay,
                    onCheckedChange = { enabled ->
                        SettingsRepository.updateSettings {
                            it.copy(enableStatusOverlay = enabled)
                        }
                    },
                )
                // 朗读通知栏开关：以前开过的人在这里能关，状态读写和
                // 常驻通知联动在 SpeakNotificationSwitchRow 里。
                SpeakNotificationSwitchRow()
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.action_close))
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}
