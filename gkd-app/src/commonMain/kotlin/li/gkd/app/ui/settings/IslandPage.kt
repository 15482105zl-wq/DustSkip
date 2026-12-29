package li.gkd.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.home.glassBackdrop
import li.gkd.app.ui.home.homeCardBorder
import li.gkd.app.ui.home.homeCardColors
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.islandOverlayGranted
import li.gkd.app.ui.platform.islandPreview
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeIslandChargingResident
import li.gkd.app.ui.platform.observeIslandEnabled
import li.gkd.app.ui.platform.observeIslandOffset
import li.gkd.app.ui.platform.openIslandOverlaySettings
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.setIslandChargingResident
import li.gkd.app.ui.platform.setIslandEnabled
import li.gkd.app.ui.platform.setIslandOffset
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.stringResource

/**
 * Dust 岛独立页：总开关、悬浮窗/通知使用权状态、挖孔微调、试弹、说明。
 * 与来电免打扰、运营商静默同骨架；设置只收在这里，设置页不再有岛开关。
 */
@Composable
fun IslandPage() {
    val mainVm = MainViewModel.requireCurrent()
    val host = LocalUiHost.current
    val enabled by observeIslandEnabled().collectAsStateWithLifecycle()
    val offset by observeIslandOffset().collectAsStateWithLifecycle()
    val chargingResident by observeIslandChargingResident().collectAsStateWithLifecycle()
    val overlayGranted = islandOverlayGranted()
    val listenerEnabled = notificationListenerEnabled()
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    GkScaffold(
        modifier = Modifier.gkTopAppBarScroll(scrollBehavior),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor =
                            dialogFillColor.copy(alpha = 0.94f),
                    ),
                navigationIcon = {
                    GkIconButton(
                        imageVector = GkIcons.ArrowBack,
                        onClick = mainVm.navigator::pop,
                    )
                },
                title = { Text(text = stringResource(Res.string.island_title)) },
            )
        },
    ) { contentPadding ->
        Column(
            modifier =
                Modifier.fillMaxSize()
                    .then(Modifier.glassBackdrop())
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState()),
        ) {
            // 状态卡：大圆圈总开关，跟免打扰/静默一个骨架。
            Card(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = itemHorizontalPadding)
                        .padding(top = 16.dp),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(
                            when {
                                enabled && !overlayGranted ->
                                    Res.string.island_status_need_overlay
                                enabled -> Res.string.island_status_on
                                else -> Res.string.island_status_off
                            },
                        ),
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            when {
                                enabled && !overlayGranted ->
                                    Res.string.island_need_overlay_subtitle
                                enabled -> Res.string.island_on_subtitle
                                else -> Res.string.island_off_subtitle
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    val green = MaterialTheme.colorScheme.primary
                    Box(
                        modifier =
                            Modifier.size(120.dp)
                                .clip(CircleShape)
                                .background(
                                    if (enabled) green
                                    else green.copy(alpha = 0.15f),
                                )
                                .border(2.dp, green, CircleShape)
                                .clickable { setIslandEnabled(!enabled) }
                                .semantics {
                                    contentDescription =
                                        if (enabled) "turn off" else "turn on"
                                },
                        contentAlignment = Alignment.Center,
                    ) {
                        GkIcon(
                            imageVector =
                                if (enabled) GkIcons.ToggleOn
                                else GkIcons.ToggleOff,
                            tint =
                                if (enabled) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    green
                                },
                            contentDescription = null,
                            modifier = Modifier.size(44.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(Res.string.island_title),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        GkSwitch(
                            checked = enabled,
                            onCheckedChange = { setIslandEnabled(it) },
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            IslandSectionTitle(stringResource(Res.string.island_overlay_title))
            Card(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = itemHorizontalPadding),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    IslandPermissionRow(
                        title = stringResource(Res.string.island_overlay_title),
                        status = stringResource(
                            if (overlayGranted) {
                                Res.string.island_overlay_granted
                            } else {
                                Res.string.island_overlay_not_granted
                            },
                        ),
                        granted = overlayGranted,
                        buttonText = stringResource(Res.string.island_overlay_open),
                        onClick = { openIslandOverlaySettings() },
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    IslandPermissionRow(
                        title = stringResource(Res.string.island_listener_title),
                        status = stringResource(
                            if (listenerEnabled) {
                                Res.string.island_listener_granted
                            } else {
                                Res.string.island_listener_not_granted
                            },
                        ),
                        granted = listenerEnabled,
                        buttonText = stringResource(Res.string.island_listener_open),
                        onClick = {
                            if (host.openNotificationListenerSettings() ==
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

            IslandSectionTitle(stringResource(Res.string.island_charging_title))
            Card(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = itemHorizontalPadding),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .clickable { setIslandChargingResident(!chargingResident) }
                            .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(Res.string.island_charging_title),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(Res.string.island_charging_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    GkSwitch(
                        checked = chargingResident,
                        onCheckedChange = { setIslandChargingResident(it) },
                    )
                }
            }

            IslandSectionTitle(stringResource(Res.string.island_offset_title))
            Card(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = itemHorizontalPadding),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        text = stringResource(Res.string.island_offset_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    IslandOffsetRow(
                        label = stringResource(Res.string.island_offset_x),
                        value = offset.first,
                        onChange = { setIslandOffset(it, offset.second) },
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    IslandOffsetRow(
                        label = stringResource(Res.string.island_offset_y),
                        value = offset.second,
                        onChange = { setIslandOffset(offset.first, it) },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { setIslandOffset(0, 0) }) {
                            Text(stringResource(Res.string.island_offset_reset))
                        }
                        val previewTitle =
                            stringResource(Res.string.island_preview_title)
                        val previewBody =
                            stringResource(Res.string.island_preview_body)
                        Button(
                            onClick = {
                                if (!islandPreview(previewTitle, previewBody)) {
                                    ToastUtils.show(
                                        Res.string.island_preview_failed.getSync(),
                                    )
                                }
                            },
                        ) {
                            Text(stringResource(Res.string.island_preview))
                        }
                    }
                }
            }

            IslandSectionTitle(stringResource(Res.string.island_notes_title))
            Card(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = itemHorizontalPadding),
                shape = RoundedCornerShape(24.dp),
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Text(
                    text = stringResource(Res.string.island_notes),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
            GkPageBottomSpace()
        }
    }
}

@Composable
private fun IslandSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier =
            Modifier.padding(
                horizontal = itemHorizontalPadding,
                vertical = 12.dp,
            ),
    )
}

@Composable
private fun IslandPermissionRow(
    title: String,
    status: String,
    granted: Boolean,
    buttonText: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = status,
                style = MaterialTheme.typography.bodyMedium,
                color =
                    if (granted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
            )
        }
        if (!granted) {
            TextButton(onClick = onClick) { Text(buttonText) }
        }
    }
}

@Composable
private fun IslandOffsetRow(
    label: String,
    value: Int,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onChange(value - 2) }) { Text("−") }
            Text(
                text = "$value dp",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            TextButton(onClick = { onChange(value + 2) }) { Text("+") }
        }
    }
}
