package li.gkd.app.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.home.GkBottomPillButton
import li.gkd.app.ui.home.GkCircleHint
import li.gkd.app.ui.home.GkPermissionPillRow
import li.gkd.app.ui.home.GkStatusCircle
import li.gkd.app.ui.home.GkUnifiedCard
import li.gkd.app.ui.home.GkUnifiedDivider
import li.gkd.app.ui.home.GkUnifiedSwitchRow
import li.gkd.app.ui.home.GkUnifiedTitle
import li.gkd.app.ui.home.glassBackdrop
import li.gkd.app.ui.home.unifiedCircleSize
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.islandOverlayGranted
import li.gkd.app.ui.platform.islandSupported
import com.dustan.skipread.island.IslandLogic
import li.gkd.app.ui.platform.islandPreviewWithReason
import li.gkd.app.ui.platform.observeIslandWindowStatus
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeIslandA11yOverlay
import li.gkd.app.ui.platform.observeIslandA11yRunning
import li.gkd.app.ui.platform.observeIslandChargingResident
import li.gkd.app.ui.platform.observeIslandDndNoPop
import li.gkd.app.ui.platform.setIslandDndNoPop
import li.gkd.app.ui.platform.observeIslandEnabled
import li.gkd.app.ui.platform.observeIslandCustomQuip
import li.gkd.app.ui.platform.observeIslandMascot
import li.gkd.app.ui.platform.pickIslandCustomMascot
import li.gkd.app.ui.platform.setIslandCustomQuip
import li.gkd.app.ui.platform.observeIslandMascotAnimation
import li.gkd.app.ui.platform.observeIslandOffset
import li.gkd.app.ui.platform.observeIslandSize
import li.gkd.app.ui.platform.observeIslandWidthAdjust
import li.gkd.app.ui.platform.openA11ySettings
import li.gkd.app.ui.platform.openIslandOverlaySettings
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.setIslandA11yOverlay
import li.gkd.app.ui.platform.setIslandChargingResident
import li.gkd.app.ui.platform.setIslandEnabled
import li.gkd.app.ui.platform.setIslandMascot
import li.gkd.app.ui.platform.setIslandMascotAnimation
import li.gkd.app.ui.platform.setIslandOffset
import li.gkd.app.ui.platform.setIslandSize
import li.gkd.app.ui.platform.setIslandWidthAdjust
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * Dust 岛独立页：总开关、悬浮窗/通知使用权状态、挖孔微调、试弹、说明。
 * 统一四件套与朗读页同规格；设置只收在这里，设置页不再有岛开关。
 */
@Composable
fun IslandPage() {
    val mainVm = MainViewModel.requireCurrent()
    val host = LocalUiHost.current
    // 授权页返回后权限状态立刻刷新，不停在旧状态。
    RefreshPermissions()
    val enabled by observeIslandEnabled().collectAsStateWithLifecycle()
    val offset by observeIslandOffset().collectAsStateWithLifecycle()
    val chargingResident by observeIslandChargingResident().collectAsStateWithLifecycle()
    val dndNoPop by observeIslandDndNoPop().collectAsStateWithLifecycle()
    val islandSize by observeIslandSize().collectAsStateWithLifecycle()
    val islandWidthAdjust by observeIslandWidthAdjust().collectAsStateWithLifecycle()
    val overlayGranted = islandOverlayGranted()
    val a11yOverlay by observeIslandA11yOverlay().collectAsStateWithLifecycle()
    val a11yRunning by observeIslandA11yRunning().collectAsStateWithLifecycle()
    val mascot by observeIslandMascot().collectAsStateWithLifecycle()
    val customQuip by observeIslandCustomQuip().collectAsStateWithLifecycle()
    val mascotAnimation by observeIslandMascotAnimation()
        .collectAsStateWithLifecycle()
    // 窗口可用：普通悬浮窗授权，或无障碍层开关开且无障碍在跑。
    // 再叠窗口真状态：无障碍层建窗失败退普通层/显示不了时
    // 如实显示，不拿权限推测报已开启、能盖横幅。
    val windowStatus by observeIslandWindowStatus()
        .collectAsStateWithLifecycle()
    val windowFailed =
        windowStatus == IslandLogic.WindowStatus.FAILED_NO_PERMISSION
    val windowFallback =
        windowStatus == IslandLogic.WindowStatus.FALLBACK_ORDINARY
    // 与首页同一口径：建窗失败态一票否决。无障碍层失败
    // 退普通层成功时状态是 FALLBACK 不是失败态；失败态
    // 还在说明普通窗也建不起来（或没普通权限），有授权
    // 也显示不了，不报可用。
    val windowGranted = IslandLogic.windowUsable(
        overlayGranted = overlayGranted,
        a11yOverlay = a11yOverlay,
        a11yRunning = a11yRunning,
        status = windowStatus,
    )
    val listenerEnabled = notificationListenerEnabled()
    if (!islandSupported()) {
        // Desktop 仅为开发宿主：岛整页禁用，只说明仅安卓可用。
        GkScaffold(
            topBar = {
                GkTopAppBar(
                    navigationIcon = {
                        GkIconButton(
                            imageVector = GkIcons.ArrowBack,
                            onClick = mainVm.navigator::pop,
                        )
                    },
                    title = { GkUnifiedTitle(stringResource(Res.string.island_title)) },
                )
            },
        ) { contentPadding ->
            BoxWithConstraints(
                Modifier.fillMaxSize()
                    .then(Modifier.glassBackdrop())
                    .padding(contentPadding)
                    .padding(horizontal = 16.dp),
            ) {
                GkUnifiedCard {
                    Text(
                        text = stringResource(Res.string.island_android_only),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                    )
                }
            }
        }
        return
    }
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
                title = { GkUnifiedTitle(stringResource(Res.string.island_title)) },
            )
        },
    ) { contentPadding ->
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .then(Modifier.glassBackdrop())
                .padding(contentPadding)
                .padding(horizontal = 16.dp),
        ) {
            val circleSize = unifiedCircleSize(maxWidth, maxHeight)
            val compact = maxHeight < 680.dp
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 大圆圈与朗读页同大小同样式：只显示状态，开关在大卡行里。
                GkStatusCircle(
                    text = stringResource(
                        when {
                            // 无障碍层失败且没普通权限：明说显示不了。
                            enabled && windowFailed ->
                                Res.string.circle_no_window
                            // 开了但没悬浮窗权限：圆圈如实显示还差权限，
                            // 点圆圈关岛，授权走下面悬浮窗权限行。
                            enabled && !windowGranted ->
                                Res.string.circle_need_permission
                            // 没通知使用权岛看不到新消息，不假开启。
                            enabled && !listenerEnabled ->
                                Res.string.circle_need_permission
                            // 退普通层能显示但盖不住横幅，如实标注。
                            enabled && windowFallback ->
                                Res.string.circle_fallback
                            enabled -> Res.string.circle_on
                            else -> Res.string.circle_off
                        },
                    ),
                    active = enabled && windowGranted && listenerEnabled &&
                        !windowFallback,
                    circleSize = circleSize,
                    compact = compact,
                    onClick = {
                        if (enabled) {
                            // 圆圈无条件可关：没悬浮窗权限也能关，
                            // 不再只跳设置死循环。授权走下面权限行。
                            setIslandEnabled(false)
                        } else {
                            setIslandEnabled(true)
                            // 关着没权限点开：引导去授权，
                            // 圆圈随即显示还差悬浮窗权限。
                            if (!windowGranted) openIslandOverlaySettings()
                        }
                    },
                )
                GkCircleHint(
                    text = stringResource(
                        when {
                            enabled && windowFailed ->
                                Res.string.island_no_window_subtitle
                            enabled && !windowGranted ->
                                Res.string.island_need_overlay_subtitle
                            enabled && !listenerEnabled ->
                                Res.string.island_need_listener_subtitle
                            enabled && windowFallback ->
                                Res.string.island_fallback_subtitle
                            enabled -> Res.string.island_on_subtitle
                            else -> Res.string.island_off_subtitle
                        },
                    ),
                )
                // 两行权限胶囊同样式：悬浮窗在上，通知使用权在下。
                // 无障碍层可用也算窗口可用：没授普通悬浮窗但无障碍
                // 层能显示时显示已完成，不再挂着去开启却点不动；
                // 点行仍可去授普通悬浮窗（两条路都通）。
                GkPermissionPillRow(
                    title = stringResource(Res.string.island_overlay_title),
                    status = stringResource(
                        if (windowGranted) Res.string.permission_done
                        else Res.string.go_enable
                    ) + if (windowGranted) "" else " \u203a",
                    granted = windowGranted,
                    onClick = { openIslandOverlaySettings() },
                )
                GkPermissionPillRow(
                    title = stringResource(Res.string.island_listener_title),
                    status = stringResource(
                        if (listenerEnabled) Res.string.permission_done
                        else Res.string.go_enable
                    ) + if (listenerEnabled) "" else " \u203a",
                    granted = listenerEnabled,
                    onClick = {
                        if (!listenerEnabled &&
                            host.openNotificationListenerSettings() ==
                                PlatformResult.Unsupported
                        ) {
                            ToastUtils.show(
                                Res.string.platform_action_unsupported.getSync(),
                            )
                        }
                    },
                )
                GkPermissionPillRow(
                    title = stringResource(Res.string.island_a11y_title),
                    status = stringResource(
                        if (a11yRunning) Res.string.permission_done
                        else Res.string.go_enable
                    ) + if (a11yRunning) "" else " \u203a",
                    granted = a11yRunning,
                    onClick = { if (!a11yRunning) openA11ySettings() },
                )
                GkUnifiedCard {
                    GkUnifiedSwitchRow(
                        title = stringResource(Res.string.island_a11y_overlay_title),
                        subtitle = stringResource(
                            when {
                                // 建窗失败退普通层时不说能盖横幅。
                                windowFallback ->
                                    Res.string.island_fallback_subtitle
                                windowFailed ->
                                    Res.string.island_no_window_subtitle
                                a11yRunning ->
                                    Res.string.island_a11y_overlay_subtitle
                                else ->
                                    Res.string.island_a11y_overlay_need_subtitle
                            },
                        ),
                        checked = a11yOverlay,
                        onCheckedChange = { checked ->
                            setIslandA11yOverlay(checked)
                            // 无障碍没开时打开开关：提示去开无障碍。
                            if (checked && !a11yRunning) openA11ySettings()
                        },
                    )
                    GkUnifiedDivider()
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 11.dp),
                    ) {
                        Text(
                            text = stringResource(Res.string.island_mascot_title),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = stringResource(
                                Res.string.island_mascot_subtitle,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            // 关/小男孩/Waller B/小猫/桃子，默认关。
                            val options = listOf(
                                Triple(0, Res.string.island_mascot_off, null),
                                Triple(
                                    1, Res.string.island_mascot_boy,
                                    Res.drawable.island_mascot_boy,
                                ),
                                Triple(
                                    2, Res.string.island_mascot_waller_b,
                                    Res.drawable.island_mascot_waller_b,
                                ),
                                Triple(
                                    3, Res.string.island_mascot_cat,
                                    Res.drawable.island_mascot_cat,
                                ),
                                Triple(
                                    4, Res.string.island_mascot_peach,
                                    Res.drawable.island_mascot_peach,
                                ),
                            )
                            options.forEach { (value, label, drawable) ->
                                val selected = mascot == value
                                Column(
                                    modifier = Modifier.weight(1f)
                                        .background(
                                            if (selected) {
                                                MaterialTheme.colorScheme
                                                    .primaryContainer
                                            } else {
                                                MaterialTheme.colorScheme
                                                    .surfaceVariant
                                            },
                                            RoundedCornerShape(16.dp),
                                        )
                                        .border(
                                            width = if (selected) 2.dp else 0.dp,
                                            color = MaterialTheme.colorScheme
                                                .primary,
                                            shape = RoundedCornerShape(16.dp),
                                        )
                                        .clickable { setIslandMascot(value) }
                                        .padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(
                                        modifier = Modifier.height(44.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (drawable != null) {
                                            Image(
                                                painter = painterResource(drawable),
                                                contentDescription =
                                                    stringResource(label),
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(44.dp)
                                                    .padding(horizontal = 4.dp),
                                            )
                                        } else {
                                            Text(
                                                text = stringResource(label),
                                                style = MaterialTheme
                                                    .typography.bodyLarge,
                                                color = MaterialTheme
                                                    .colorScheme
                                                    .onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(label),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme
                                                .onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme
                                                .onSurfaceVariant
                                        },
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    Column(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 11.dp),
                    ) {
                        // 大按钮整行可点：小文字按钮点不中像没反应。
                        Button(
                            onClick = { pickIslandCustomMascot() },
                            modifier = Modifier.fillMaxWidth()
                                .height(52.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Text(
                                stringResource(
                                    Res.string.island_mascot_custom_pick,
                                ) + if (mascot == 5) " ✓" else "",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = customQuip,
                            onValueChange = { setIslandCustomQuip(it) },
                            label = {
                                Text(
                                    stringResource(
                                        Res.string.island_mascot_custom_quip,
                                    ),
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    GkUnifiedDivider()
                    // 形象动画开关无反应要明说：没选形象/岛关着
                    // 时副标题直接写清原因，拨开关再弹提示，
                    // 不让用户对着没变化的画面猜。
                    val mascotAnimationHint =
                        IslandLogic.mascotAnimationHint(mascot, enabled)
                    GkUnifiedSwitchRow(
                        title = stringResource(
                            Res.string.island_mascot_animation_title,
                        ),
                        subtitle = stringResource(
                            when (mascotAnimationHint) {
                                IslandLogic.MascotAnimationHint
                                    .NEED_MASCOT ->
                                    Res.string
                                        .island_mascot_animation_need_mascot
                                IslandLogic.MascotAnimationHint
                                    .NEED_ISLAND ->
                                    Res.string
                                        .island_mascot_animation_need_island
                                IslandLogic.MascotAnimationHint.NONE ->
                                    Res.string
                                        .island_mascot_animation_subtitle
                            },
                        ),
                        checked = mascotAnimation,
                        onCheckedChange = { checked ->
                            setIslandMascotAnimation(checked)
                            if (checked &&
                                mascotAnimationHint !=
                                IslandLogic.MascotAnimationHint.NONE
                            ) {
                                ToastUtils.show(
                                    when (mascotAnimationHint) {
                                        IslandLogic.MascotAnimationHint
                                            .NEED_MASCOT ->
                                            Res.string
                                                .island_mascot_animation_need_mascot
                                        else ->
                                            Res.string
                                                .island_mascot_animation_need_island
                                    }.getSync(),
                                )
                            }
                        },
                    )
                    GkUnifiedDivider()
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 11.dp),
                    ) {
                        Text(
                            text = stringResource(Res.string.island_size_title),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = stringResource(Res.string.island_size_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val labels = listOf(
                                Res.string.island_size_default,
                                Res.string.island_size_large,
                                Res.string.island_size_xlarge,
                            )
                            labels.forEachIndexed { level, label ->
                                val selected = islandSize == level
                                Box(
                                    modifier = Modifier.weight(1f)
                                        .background(
                                            if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant
                                            },
                                            RoundedCornerShape(50),
                                        )
                                        .clickable { setIslandSize(level) }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = stringResource(label),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                        }
                    }
                    GkUnifiedDivider()
                    GkUnifiedSwitchRow(
                        title = stringResource(Res.string.island_charging_title),
                        subtitle = stringResource(Res.string.island_charging_subtitle),
                        checked = chargingResident,
                        onCheckedChange = { setIslandChargingResident(it) },
                    )
                    GkUnifiedDivider()
                    GkUnifiedSwitchRow(
                        title = stringResource(
                            Res.string.island_dnd_no_pop_title,
                        ),
                        subtitle = stringResource(
                            Res.string.island_dnd_no_pop_subtitle,
                        ),
                        checked = dndNoPop,
                        onCheckedChange = { setIslandDndNoPop(it) },
                    )
                    GkUnifiedDivider()
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 11.dp),
                    ) {
                        Text(
                            text = stringResource(Res.string.island_offset_title),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = stringResource(Res.string.island_offset_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        IslandOffsetRow(
                            label = stringResource(Res.string.island_offset_x),
                            value = offset.first,
                            onChange = { setIslandOffset(it, offset.second) },
                        )
                        IslandOffsetRow(
                            label = stringResource(Res.string.island_offset_y),
                            value = offset.second,
                            onChange = { setIslandOffset(offset.first, it) },
                        )
                        // 左右加宽与上下/左右同组微调，不再单独成组。
                        IslandOffsetRow(
                            label = stringResource(Res.string.island_width_label),
                            value = islandWidthAdjust,
                            step = 4,
                            onChange = { setIslandWidthAdjust(it) },
                        )
                        TextButton(
                            onClick = {
                                setIslandOffset(0, 0)
                                setIslandWidthAdjust(0)
                            },
                        ) {
                            Text(stringResource(Res.string.island_offset_reset))
                        }
                    }
                }
                val previewTitle = stringResource(Res.string.island_preview_title)
                val previewBody = stringResource(Res.string.island_preview_body)
                GkBottomPillButton(
                    text = stringResource(Res.string.island_preview),
                    onClick = {
                        val result = islandPreviewWithReason(
                            previewTitle, previewBody,
                        )
                        if (result != IslandLogic.PreviewResult.OK) {
                            ToastUtils.show(
                                when (result) {
                                    IslandLogic.PreviewResult
                                        .BLOCKED_BY_CONTENT ->
                                        Res.string
                                            .island_preview_blocked_content
                                    IslandLogic.PreviewResult.SUPPRESSED ->
                                        Res.string.island_preview_suppressed
                                    IslandLogic.PreviewResult
                                        .ALREADY_PREVIEWING ->
                                        Res.string.island_preview_already
                                    else ->
                                        Res.string.island_preview_no_permission
                                }.getSync(),
                            )
                        }
                    },
                )
                GkUnifiedCard {
                    Text(
                        text = stringResource(Res.string.island_notes_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                    )
                    GkUnifiedDivider()
                    Text(
                        text = stringResource(Res.string.island_notes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                GkPageBottomSpace()
            }
        }
    }
}

@Composable
private fun IslandOffsetRow(
    label: String,
    value: Int,
    step: Int = 2,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onChange(value - step) }) { Text("\u2212") }
            Text(
                text = "$value dp",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            TextButton(onClick = { onChange(value + step) }) { Text("+") }
        }
    }
}
