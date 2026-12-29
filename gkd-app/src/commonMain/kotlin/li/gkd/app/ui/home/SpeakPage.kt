package li.gkd.app.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import li.gkd.app.ui.component.GkTopAppBar
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.navigation.SpeakAppsRoute
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.navigation.SpeakSettingsRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeShakeSensitivity
import li.gkd.app.ui.platform.observeSpeakMasterEnabled
import li.gkd.app.ui.platform.observeSpeakRunning
import li.gkd.app.ui.platform.requestSpeakRebindManual
import li.gkd.app.ui.platform.observeSpeakSelectedCount
import li.gkd.app.ui.platform.observeSpeakShakeStop
import li.gkd.app.ui.platform.observeSpeakSpeaking
import li.gkd.app.ui.platform.speakLegacyImportFailed
import li.gkd.app.ui.platform.observeSpeakVolumeStop
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.setShakeSensitivity
import li.gkd.app.ui.platform.setSpeakShakeStop
import li.gkd.app.ui.platform.setSpeakVolumeStop
import li.gkd.app.ui.platform.speakTest
import li.gkd.app.ui.platform.stopSpeakAll
import li.gkd.app.ui.platform.stopSpeakCurrent
import li.gkd.app.ui.platform.toggleSpeakMaster
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.stringResource

/**
 * 朗读页：顶部大圆圈（朗读中/已暂停/正在念变停下，点停当前条、
 * 长按全部停，未朗读点按翻转总开关），下面念哪些应用、按音量键
 * 就停、摇一摇就停和灵敏度、试听一条、朗读设置。停止全走
 * DustSkip 自己的音量变化监听和摇一摇，不依赖无障碍。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun speakPage(): ScaffoldExt {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    RefreshPermissions()
    return ScaffoldExt(
        BottomNavItem.Speak,
        topBar = {
            GkTopAppBar(
                canScroll = false,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                navigationIcon = {
                    li.gkd.app.ui.component.GkIconButton(
                        imageVector = GkIcons.ArrowBack,
                        onClick = mainVm.navigator::pop,
                    )
                },
                title = {
                    Text(
                        text = BottomNavItem.Speak.label,
                        fontFamily = FontFamily.Serif,
                        fontSize = 28.sp,
                        lineHeight = 34.sp,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                },
            )
        },
    ) { padding ->
        val permissionGranted = notificationListenerEnabled()
        // 与首页同一状态源：已授权但服务没绑上算未连接，不算朗读中。
        val isRunning by observeSpeakRunning().collectAsStateWithLifecycle()
        val notConnected = permissionGranted && !isRunning
        val store by SettingsRepository.settings.collectAsStateWithLifecycle()
        val masterEnabled by observeSpeakMasterEnabled().collectAsStateWithLifecycle()
        val speaking by observeSpeakSpeaking().collectAsStateWithLifecycle()
        val selectedCount by observeSpeakSelectedCount().collectAsStateWithLifecycle()
        val volumeStop by observeSpeakVolumeStop().collectAsStateWithLifecycle()
        val shakeStop by observeSpeakShakeStop().collectAsStateWithLifecycle()
        val shakeSensitivity by observeShakeSensitivity().collectAsStateWithLifecycle()
        val haptic = LocalHapticFeedback.current
        // 正常一屏全显示：圆圈大小按可用高度自适应，矮屏自动缩小
        // 圆圈和间距。字体放大或横屏放不下时整页可上下滑，
        // 底部按钮不被裁掉；放得下时样子不变。
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .then(Modifier.glassBackdrop())
                .padding(padding)
                .padding(horizontal = 16.dp),
        ) {
            val circleSize = minOf(maxWidth * 0.46f, maxHeight * 0.24f).coerceIn(104.dp, 176.dp)
            val compact = maxHeight < 680.dp
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
            // 朗读自己的权限区：只通知使用权。保活引导留首页，不在这里重复；
            // 不用朗读的人不用开，也不影响跳广告。
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
                onClick = {
                    if (!permissionGranted) {
                        if (host.openNotificationListenerSettings() ==
                            PlatformResult.Unsupported
                        ) {
                            ToastUtils.show(
                                Res.string.platform_action_unsupported.getSync(),
                            )
                        }
                    }
                },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(Res.string.notification_listener_label),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        )
                        Text(
                            text =
                                stringResource(
                                    if (permissionGranted) Res.string.permission_done
                                    else Res.string.speak_permission_needed
                                ),
                            style = MaterialTheme.typography.bodyMedium,
                            color =
                                if (permissionGranted)
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.error,
                        )
                    }
                    if (!permissionGranted) {
                        Text(
                            text = stringResource(Res.string.go_enable) + " ›",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            // 大圆圈：正在念显示停下；没开通知读取显示未开启，
            // 点它去授权页，不偷偷翻总开关。
            Box(
                modifier = Modifier.size(circleSize)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), CircleShape)
                    .combinedClickable(
                        onClickLabel = stringResource(
                            when {
                                speaking -> Res.string.speak_circle_hint_speaking
                                !permissionGranted -> Res.string.speak_circle_hint_no_permission
                                notConnected -> Res.string.speak_circle_hint_not_connected
                                masterEnabled -> Res.string.speak_circle_hint_on
                                else -> Res.string.speak_circle_hint_off
                            },
                        ),
                        onLongClickLabel = if (speaking) {
                            stringResource(Res.string.speak_circle_hint_speaking)
                        } else {
                            null
                        },
                        onClick = {
                            when {
                                speaking -> stopSpeakCurrent()
                                !permissionGranted -> {
                                    if (host.openNotificationListenerSettings() ==
                                        PlatformResult.Unsupported
                                    ) {
                                        ToastUtils.show(
                                            Res.string.platform_action_unsupported.getSync(),
                                        )
                                    }
                                }
                                notConnected -> {
                                    // 与首页一致：主动请系统重绑，不翻总开关。
                                    requestSpeakRebindManual()
                                    ToastUtils.show(
                                        Res.string.speak_status_starting.getSync(),
                                    )
                                }
                                else -> toggleSpeakMaster()
                            }
                        },
                        onLongClick = {
                            if (speaking) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                stopSpeakAll()
                            }
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(circleSize * 0.84f)
                        .clip(CircleShape)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primaryContainer,
                                    MaterialTheme.colorScheme.surface,
                                ),
                            ),
                        )
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(
                            when {
                                speaking -> Res.string.speak_circle_stop
                                !permissionGranted -> Res.string.speak_circle_not_enabled
                                notConnected -> Res.string.speak_circle_not_connected
                                masterEnabled -> Res.string.speak_circle_reading
                                else -> Res.string.speak_circle_paused
                            },
                        ),
                        color = if (speaking || (isRunning && masterEnabled)) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontSize = if (compact) 24.sp else 28.sp,
                        fontFamily = FontFamily.Serif,
                        letterSpacing = 4.sp,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = stringResource(
                    when {
                        speaking -> Res.string.speak_circle_hint_speaking
                        !permissionGranted -> Res.string.speak_circle_hint_no_permission
                        notConnected -> Res.string.speak_circle_hint_not_connected
                        masterEnabled -> Res.string.speak_circle_hint_on
                        else -> Res.string.speak_circle_hint_off
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (speakLegacyImportFailed()) {
                Text(
                    text = stringResource(Res.string.speak_legacy_import_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column {
                    SpeakNavRow(
                        title = stringResource(Res.string.speak_choose_apps),
                        subtitle = stringResource(
                            if (selectedCount == 0) Res.string.speak_choose_apps_none
                            else Res.string.speak_choose_apps_some,
                        ),
                        value = stringResource(
                            Res.string.speak_apps_count,
                            selectedCount.toString(),
                        ),
                        onClick = { mainVm.navigator.navigate(SpeakAppsRoute) },
                    )
                    SpeakDivider()
                    SpeakSwitchRow(
                        title = stringResource(Res.string.speak_volume_stop),
                        subtitle = stringResource(Res.string.speak_volume_stop_summary),
                        checked = volumeStop,
                        onCheckedChange = {
                            setSpeakVolumeStop(it)
                            if (it && store.captureVolumeChange) {
                                ToastUtils.show(
                                    Res.string.speak_volume_snapshot_conflict.getSync(),
                                )
                            }
                        },
                    )
                    if (volumeStop && store.captureVolumeChange) {
                        Text(
                            text = stringResource(
                                Res.string.speak_volume_snapshot_conflict,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                        )
                    }
                    SpeakDivider()
                    SpeakSwitchRow(
                        title = stringResource(Res.string.speak_shake_stop),
                        subtitle = stringResource(Res.string.speak_shake_stop_summary),
                        checked = shakeStop,
                        onCheckedChange = { setSpeakShakeStop(it) },
                    )
                    SpeakDivider()
                    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 11.dp)) {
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
                                text = stringResource(
                                    sensitivityBandResource(sliderPosition.roundToInt()),
                                ) + " · " + sliderPosition.roundToInt().toString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        // 设计图滑块：细轨道 6dp 圆角，已选银色，圆形滑块 24dp。
                        val silver = if (LocalDarkTheme.current) Color(0xFFB9C2CF) else Color(0xFF525C6B)
                        Slider(
                            value = sliderPosition,
                            onValueChange = { sliderPosition = it },
                            onValueChangeFinished = {
                                setShakeSensitivity(sliderPosition.roundToInt())
                            },
                            valueRange = 0f..100f,
                            enabled = shakeStop,
                            colors = SliderDefaults.colors(
                                thumbColor = silver,
                                activeTrackColor = silver,
                                inactiveTrackColor =
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                                disabledThumbColor = silver.copy(alpha = 0.5f),
                                disabledActiveTrackColor = silver.copy(alpha = 0.5f),
                            ),
                            thumb = {
                                Box(
                                    Modifier.size(24.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (shakeStop) silver
                                            else silver.copy(alpha = 0.5f)
                                        )
                                        .border(
                                            1.dp,
                                            MaterialTheme.colorScheme.outline
                                                .copy(alpha = 0.45f),
                                            CircleShape,
                                        )
                                )
                            },
                            track = {
                                val fraction =
                                    (sliderPosition / 100f).coerceIn(0f, 1f)
                                Box(
                                    Modifier.fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(
                                            MaterialTheme.colorScheme.outline
                                                .copy(alpha = 0.35f)
                                        )
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth(fraction)
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(
                                                if (shakeStop) silver
                                                else silver.copy(alpha = 0.5f)
                                            )
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    SpeakDivider()
                    SpeakNavRow(
                        title = stringResource(Res.string.speak_more_settings),
                        subtitle = stringResource(Res.string.speak_description),
                        value = "",
                        onClick = { mainVm.navigator.navigate(SpeakSettingsRoute) },
                    )
                }
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(50),
                colors = homeCardColors,
                border = homeCardBorder,
                onClick = {
                    if (host.speakTest() == PlatformResult.Unsupported) {
                        ToastUtils.show(Res.string.platform_action_unsupported.getSync())
                    }
                },
            ) {
                Box(
                    Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(Res.string.speak_test),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            // 滑到底时试听按钮下面留一口气，不贴着底部导航。
            Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SpeakDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
    )
}

@Composable
private fun SpeakNavRow(
    title: String,
    subtitle: String,
    value: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (value.isNotEmpty()) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            GkIcon(
                imageVector = GkIcons.KeyboardArrowRight,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                contentDescription = null,
            )
    }
}

@Composable
private fun SpeakSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(itemHorizontalPadding))
        GkSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 灵敏度滑条档位：0–33 低，34–66 中，67–100 高。 */
private fun sensitivityBandResource(value: Int) =
    when (value) {
        in 0..33 -> Res.string.sensitivity_low
        in 34..66 -> Res.string.sensitivity_medium
        else -> Res.string.sensitivity_high
    }
