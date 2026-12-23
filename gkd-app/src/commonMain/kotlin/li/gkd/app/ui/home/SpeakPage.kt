package li.gkd.app.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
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
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.navigation.SpeakAppsRoute
import li.gkd.app.ui.navigation.SpeakSettingsRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeShakeSensitivity
import li.gkd.app.ui.platform.observeSpeakMasterEnabled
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
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun speakPage(): ScaffoldExt {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    RefreshPermissions()
    return ScaffoldExt(BottomNavItem.Speak) { padding ->
        val permissionGranted = notificationListenerEnabled()
        val masterEnabled by observeSpeakMasterEnabled().collectAsStateWithLifecycle()
        val speaking by observeSpeakSpeaking().collectAsStateWithLifecycle()
        val selectedCount by observeSpeakSelectedCount().collectAsStateWithLifecycle()
        val volumeStop by observeSpeakVolumeStop().collectAsStateWithLifecycle()
        val shakeStop by observeSpeakShakeStop().collectAsStateWithLifecycle()
        val shakeSensitivity by observeShakeSensitivity().collectAsStateWithLifecycle()
        val haptic = LocalHapticFeedback.current
        Column(
            Modifier.fillMaxSize()
                .then(Modifier.glassBackdrop())
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(horizontal = itemHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(8.dp))
            // 大圆圈：正在念显示停下；没开通知读取显示未开启，
            // 点它去授权页，不偷偷翻总开关。
            Box(
                modifier = Modifier.size(190.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), CircleShape)
                    .combinedClickable(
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
                    modifier = Modifier.size(160.dp)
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
                                masterEnabled -> Res.string.speak_circle_reading
                                else -> Res.string.speak_circle_paused
                            },
                        ),
                        color = if (speaking || (permissionGranted && masterEnabled)) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontSize = 30.sp,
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
                        masterEnabled -> Res.string.speak_circle_hint_on
                        else -> Res.string.speak_circle_hint_off
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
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
                shape = MaterialTheme.shapes.large,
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
                    SpeakSwitchRow(
                        title = stringResource(Res.string.speak_volume_stop),
                        subtitle = stringResource(Res.string.speak_volume_stop_summary),
                        checked = volumeStop,
                        onCheckedChange = { setSpeakVolumeStop(it) },
                    )
                    SpeakSwitchRow(
                        title = stringResource(Res.string.speak_shake_stop),
                        subtitle = stringResource(Res.string.speak_shake_stop_summary),
                        checked = shakeStop,
                        onCheckedChange = { setSpeakShakeStop(it) },
                    )
                    Column(Modifier.fillMaxWidth().padding(itemVerticalPadding)) {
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
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (shakeStop) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = sliderPosition.roundToInt().toString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (shakeStop) MaterialTheme.colorScheme.primary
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
                            enabled = shakeStop,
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
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = homeCardColors,
                border = homeCardBorder,
                onClick = {
                    if (host.speakTest() == PlatformResult.Unsupported) {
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
                            text = stringResource(Res.string.speak_test),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = stringResource(Res.string.speak_test_sent),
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
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = homeCardColors,
                border = homeCardBorder,
                onClick = { mainVm.navigator.navigate(SpeakSettingsRoute) },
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
                            text = stringResource(Res.string.speak_more_settings),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = stringResource(Res.string.speak_description),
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

@Composable
private fun SpeakNavRow(
    title: String,
    subtitle: String,
    value: String,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(itemVerticalPadding),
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
}

@Composable
private fun SpeakSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(itemVerticalPadding),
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
