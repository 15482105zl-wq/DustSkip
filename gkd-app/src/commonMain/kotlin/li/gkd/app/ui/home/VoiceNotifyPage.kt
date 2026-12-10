package li.gkd.app.ui.home

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeVoiceNotifyRunning
import li.gkd.app.ui.platform.observeVoiceNotifySuspended
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.openVoiceNotifyAppList
import li.gkd.app.ui.platform.openVoiceNotifySettings
import li.gkd.app.ui.platform.sendVoiceNotifyTestNotification
import li.gkd.app.ui.platform.toggleVoiceNotifySuspend
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.stringResource

/**
 * 朗读页：开关、选择朗读哪些应用、试听、更多设置。
 * 状态标题/副标题、点按行为照 VN 原版 MainScreen.kt：
 * 运行中点状态行是暂停/激活（toggleSuspend），未运行时点状态行是打开通知使用权设置，
 * 长按状态行也是打开通知使用权设置（直达 Intent）。
 * 选应用直接打开 VN 的应用列表，试听按原样发一条测试通知（5 秒后朗读），
 * TTS、音频焦点、摇动静音、安静时段这些细项仍在 VN 自己的设置页里，点“更多设置”进去。
 * VN 原版没有“今天读了 X 条”这种计数，这里也不编数字。
 */
@Composable
fun voiceNotifyPage(): ScaffoldExt {
    val host = LocalUiHost.current
    RefreshPermissions()
    val listenerEnabled = notificationListenerEnabled()
    val isRunning by observeVoiceNotifyRunning().collectAsStateWithLifecycle()
    val isSuspended by observeVoiceNotifySuspended().collectAsStateWithLifecycle()
    val openListenerSettings = {
        if (host.openNotificationListenerSettings() == PlatformResult.Unsupported) {
            ToastUtils.show(Res.string.platform_action_unsupported.getSync())
        }
    }
    val statusTitle =
        stringResource(
            when {
                isSuspended && isRunning -> Res.string.voice_notify_suspended
                isRunning -> Res.string.voice_notify_running
                else -> Res.string.voice_notify_stopped
            },
        )
    val statusSummary =
        stringResource(
            when {
                isSuspended && isRunning -> Res.string.voice_notify_status_suspended
                listenerEnabled -> Res.string.voice_notify_status_enabled
                else -> Res.string.voice_notify_status_disabled
            },
        )
    val appListOpenLabel = stringResource(Res.string.voice_notify_choose_apps)
    val testOpenLabel = stringResource(Res.string.voice_notify_test)
    val settingsOpenLabel = stringResource(Res.string.voice_notify_more_settings)
    return ScaffoldExt(BottomNavItem.VoiceNotify) { padding ->
        val isDark = LocalDarkTheme.current
        Column(
            Modifier.fillMaxSize()
                .then(if (isDark) Modifier else Modifier.lightGlassBackdrop())
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(horizontal = itemHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .combinedClickable(
                                onClickLabel = statusTitle,
                                onClick = {
                                    if (isRunning) {
                                        if (
                                            toggleVoiceNotifySuspend() ==
                                                PlatformResult.Unsupported
                                        ) {
                                            ToastUtils.show(
                                                Res.string.platform_action_unsupported.getSync(),
                                            )
                                        }
                                    } else {
                                        openListenerSettings()
                                    }
                                },
                                onLongClickLabel =
                                    stringResource(Res.string.permission_open_settings),
                                onLongClick = openListenerSettings,
                            )
                            .padding(itemVerticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GkIcon(
                        imageVector = GkIcons.VolumeUp,
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.primary,
                        contentDescription = null,
                    )
                    Spacer(modifier = Modifier.width(itemHorizontalPadding))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = statusTitle,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = statusSummary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Card(
                modifier =
                    Modifier.fillMaxWidth().semantics {
                        this.onClick(
                            label = appListOpenLabel,
                            action = null,
                        )
                    },
                shape = MaterialTheme.shapes.large,
                colors = homeCardColors,
                border = homeCardBorder,
                onClick = {
                    if (host.openVoiceNotifyAppList() == PlatformResult.Unsupported) {
                        ToastUtils.show(Res.string.platform_action_unsupported.getSync())
                    }
                },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(itemVerticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GkIcon(
                        imageVector = GkIcons.Apps,
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.primary,
                        contentDescription = null,
                    )
                    Spacer(modifier = Modifier.width(itemHorizontalPadding))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(Res.string.voice_notify_choose_apps),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    GkIcon(
                        imageVector = GkIcons.KeyboardArrowRight,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        contentDescription = null,
                    )
                }
            }
            Card(
                modifier =
                    Modifier.fillMaxWidth().semantics {
                        this.onClick(
                            label = testOpenLabel,
                            action = null,
                        )
                    },
                shape = MaterialTheme.shapes.large,
                colors = homeCardColors,
                border = homeCardBorder,
                onClick = {
                    if (host.sendVoiceNotifyTestNotification() == PlatformResult.Unsupported) {
                        ToastUtils.show(Res.string.platform_action_unsupported.getSync())
                    }
                },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(itemVerticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GkIcon(
                        imageVector = GkIcons.PlayArrow,
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.primary,
                        contentDescription = null,
                    )
                    Spacer(modifier = Modifier.width(itemHorizontalPadding))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(Res.string.voice_notify_test),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = stringResource(Res.string.voice_notify_test_sent),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    GkIcon(
                        imageVector = GkIcons.KeyboardArrowRight,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        contentDescription = null,
                    )
                }
            }
            Card(
                modifier =
                    Modifier.fillMaxWidth().semantics {
                        this.onClick(
                            label = settingsOpenLabel,
                            action = null,
                        )
                    },
                shape = MaterialTheme.shapes.large,
                colors = homeCardColors,
                border = homeCardBorder,
                onClick = {
                    if (host.openVoiceNotifySettings() == PlatformResult.Unsupported) {
                        ToastUtils.show(Res.string.platform_action_unsupported.getSync())
                    }
                },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(itemVerticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GkIcon(
                        imageVector = GkIcons.Settings,
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.primary,
                        contentDescription = null,
                    )
                    Spacer(modifier = Modifier.width(itemHorizontalPadding))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(Res.string.voice_notify_more_settings),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = stringResource(Res.string.voice_notify_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    GkIcon(
                        imageVector = GkIcons.KeyboardArrowRight,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        contentDescription = null,
                    )
                }
            }
            GkPageBottomSpace()
        }
    }
}
