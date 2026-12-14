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
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkExpandableSection
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.companionServiceEnabled
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeShakeSensitivity
import li.gkd.app.ui.platform.observeShakeThreshold
import li.gkd.app.ui.platform.observeVoiceNotifyRunning
import li.gkd.app.ui.platform.observeVoiceNotifySuspended
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.openVoiceNotifyAppList
import li.gkd.app.ui.platform.openVoiceNotifySettings
import li.gkd.app.ui.platform.sendVoiceNotifyTestNotification
import li.gkd.app.ui.platform.setShakeMuteEnabled
import li.gkd.app.ui.platform.setShakeSensitivity
import li.gkd.app.ui.platform.toggleVoiceNotifySuspend
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.stringResource

/**
 * 朗读页：开关、选择朗读哪些应用、试听、更多设置。
 * 状态标题/副标题照 VN 原版 MainScreen.kt；暂停/继续用状态卡右侧开关
 * （开=朗读，关=暂停，toggleSuspend），未授权时点状态行是打开通知使用权设置，
 * 已授权但服务未跑时点状态行只提示等系统绑定（权限已经是开的，不再跳设置页），
 * 长按状态行也是打开通知使用权设置（直达 Intent）。
 * 选应用直接打开 VN 的应用列表，试听按原样发一条测试通知（5 秒后朗读），
 * TTS、音频焦点、安静时段这些细项仍在 VN 自己的设置页里，点“更多设置”进去；
 * 摇动静音挪到了这里的静音设置组（开关 + 灵敏度滑条），更多设置里那一项删掉了。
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
    // 状态标题/副标题按“运行中 / 已暂停 / 未授权”三态写，与首页朗读卡同一口径：
    // 已授权但服务还没跑起来时写“正在启动”，点按只提示等系统绑定，不跳设置页
    //（权限已经是开的，跳过去用户无处可点）。
    val statusTitle =
        stringResource(
            when {
                isSuspended && isRunning -> Res.string.voice_notify_card_paused_title
                isRunning -> Res.string.voice_notify_running
                !listenerEnabled -> Res.string.voice_notify_stopped
                else -> Res.string.voice_notify_starting
            },
        )
    val statusSummary =
        stringResource(
            when {
                isSuspended && isRunning -> Res.string.voice_notify_status_suspended
                isRunning -> Res.string.voice_notify_status_enabled
                !listenerEnabled -> Res.string.voice_notify_status_disabled
                else -> Res.string.voice_notify_status_starting
            },
        )
    val appListOpenLabel = stringResource(Res.string.voice_notify_choose_apps)
    val testOpenLabel = stringResource(Res.string.voice_notify_test)
    val settingsOpenLabel = stringResource(Res.string.voice_notify_more_settings)
    return ScaffoldExt(BottomNavItem.VoiceNotify) { padding ->
        Column(
            Modifier.fillMaxSize()
                .then(Modifier.glassBackdrop())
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
                                    // 运行中暂停/继续只走右侧开关，点卡片不再切换，
                                    // 免得点开关附近误触卡片把状态又拨回去。
                                    if (!isRunning && !listenerEnabled) {
                                        openListenerSettings()
                                    } else if (!isRunning) {
                                        ToastUtils.show(
                                            Res.string.voice_notify_status_starting.getSync(),
                                        )
                                    }
                                },
                                onLongClickLabel =
                                    stringResource(Res.string.permission_open_settings),
                                onLongClick = openListenerSettings,
                            )
                            .padding(itemVerticalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 状态图标随状态变：运行中亮绿，暂停/未授权/启动中变灰。
                    GkIcon(
                        imageVector = GkIcons.VolumeUp,
                        modifier = Modifier.size(24.dp),
                        tint =
                            if (isRunning && !isSuspended) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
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
                    // 暂停/继续开关：开=朗读，关=暂停。只在服务运行中显示，
                    // 未授权/启动中不放拨了没反应的开关。开关位置、标题、图标
                    // 都由同一组 isRunning/isSuspended 推导，三处一起跟状态走。
                    if (isRunning) {
                        Spacer(modifier = Modifier.width(itemHorizontalPadding))
                        GkSwitch(
                            checked = !isSuspended,
                            onCheckedChange = { reading ->
                                // 只在目标状态和当前状态不一致时才切换，
                                // 防止状态回流前重复拨动把状态拨反。
                                if (reading == isSuspended &&
                                    toggleVoiceNotifySuspend() ==
                                        PlatformResult.Unsupported
                                ) {
                                    ToastUtils.show(
                                        Res.string.platform_action_unsupported.getSync(),
                                    )
                                }
                            },
                        )
                    }
                }
            }
            // 静音设置组：默认收起，只显示组标题行，点开才展开。
            // 音量静音（开关）+ 摇动静音（开关）+ 灵敏度滑条。
            val store by SettingsRepository.settings.collectAsStateWithLifecycle()
            val companionEnabled = companionServiceEnabled()
            val shakeThreshold by observeShakeThreshold().collectAsStateWithLifecycle()
            val shakeSensitivity by observeShakeSensitivity().collectAsStateWithLifecycle()
            val shakeEnabled = shakeThreshold > 0
            var muteExpanded by remember { mutableStateOf(false) }
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                GkExpandableSection(
                    expanded = muteExpanded,
                    onToggle = { muteExpanded = !muteExpanded },
                    header = { indicator ->
                        Row(
                            Modifier.fillMaxWidth().padding(itemVerticalPadding),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            GkIcon(
                                imageVector = GkIcons.VolumeOff,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.primary,
                                contentDescription = null,
                            )
                            Spacer(modifier = Modifier.width(itemHorizontalPadding))
                            Text(
                                text = stringResource(Res.string.mute_settings),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f),
                            )
                            indicator()
                        }
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(itemVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(Res.string.volume_key_mute),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = stringResource(Res.string.volume_key_mute_summary),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(itemHorizontalPadding))
                        GkSwitch(
                            checked = store.volumeKeySilence,
                            onCheckedChange = { enabled ->
                                SettingsRepository.updateSettings {
                                    it.copy(volumeKeySilence = enabled)
                                }
                            },
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(itemVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(Res.string.shake_mute),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = stringResource(Res.string.shake_mute_summary),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(itemHorizontalPadding))
                        GkSwitch(
                            checked = shakeEnabled,
                            onCheckedChange = { setShakeMuteEnabled(it) },
                        )
                    }
                    Column(
                        Modifier.fillMaxWidth().padding(itemVerticalPadding),
                    ) {
                        var sliderPosition by remember(shakeSensitivity) {
                            mutableFloatStateOf(shakeSensitivity.toFloat())
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(Res.string.shake_sensitivity),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text =
                                    stringResource(
                                        sensitivityBandResource(sliderPosition.roundToInt()),
                                    ),
                                style = MaterialTheme.typography.bodyMedium,
                                color =
                                    if (shakeEnabled) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = sliderPosition.roundToInt().toString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color =
                                    if (shakeEnabled) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                        Slider(
                            value = sliderPosition,
                            onValueChange = { sliderPosition = it },
                            onValueChangeFinished = {
                                setShakeSensitivity(sliderPosition.roundToInt())
                            },
                            valueRange = 0f..100f,
                            enabled = shakeEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(Res.string.sensitivity_low),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(Res.string.sensitivity_high),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            // 自动化模式下音量键静音全靠配套服务接键：配套服务一次都没加进来过
            // （特权从未连上），音量键就没人接、静音全程失效，页面上又看不出异常。
            // 出现这种情况时直接提示，点开进特权服务页重新连接。
            if (store.useAutomation && !companionEnabled) {
                val mainVm = MainViewModel.requireCurrent()
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    colors = homeCardColors,
                    border = homeCardBorder,
                    onClick = { mainVm.navigator.navigate(PrivilegeServiceRoute) },
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(itemVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GkIcon(
                            imageVector = GkIcons.WarningAmber,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.error,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.width(itemHorizontalPadding))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text =
                                    stringResource(
                                        Res.string.volume_key_companion_missing_title,
                                    ),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text =
                                    stringResource(
                                        Res.string.volume_key_companion_missing_text,
                                    ),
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

/** 灵敏度滑条档位：0–33 低，34–66 中，67–100 高。 */
private fun sensitivityBandResource(value: Int) =
    when (value) {
        in 0..33 -> Res.string.sensitivity_low
        in 34..66 -> Res.string.sensitivity_medium
        else -> Res.string.sensitivity_high
    }
