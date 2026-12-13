package li.gkd.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.META
import li.gkd.app.model.findOption
import li.gkd.app.network.AppLinks
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.rule.RuleGroupSummary
import li.gkd.app.settings.AutomatorMode
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.state.Loadable
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.glassSurface
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPermissionRestrictionDialog
import li.gkd.app.ui.component.GkPullToRefreshBox
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.component.rememberColumnScrollState
import li.gkd.app.ui.navigation.ActionLogRoute
import li.gkd.app.ui.navigation.CallDndRoute
import li.gkd.app.ui.navigation.PermissionSetupRoute
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.navigation.WorkModeRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.animationsEnabled
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeVoiceNotifyRunning
import li.gkd.app.ui.platform.observeVoiceNotifySuspended
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.switchAutomator
import li.gkd.app.ui.platform.toggleVoiceNotifySuspend
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.ui.settings.CallDndUiSnapshot
import li.gkd.app.ui.settings.callDndStateFlow
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.ui.subscription.SubsManageUiState
import li.gkd.app.ui.subscription.subsDisplayName
import li.gkd.app.util.ToastUtils
import java.time.LocalDate
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
fun dashboardSummary(groups: RuleGroupSummary): String? =
    listOfNotNull(
            if (groups.globalGroups.isNotEmpty())
                stringResource(
                    Res.string.subscription_global_count,
                    groups.globalGroups.size.toString(),
                )
            else null,
            if (groups.appGroupSize > 0)
                stringResource(
                    Res.string.subscription_app_rule_counts,
                    groups.appSize.toString(),
                    groups.appGroupSize.toString(),
                )
            else null,
        )
        .joinToString("/")
        .takeIf { it.isNotEmpty() }

/** 首页入场动效只在每次打开应用后的第一次进入首页时做一次。 */
private object HomeEntranceState {
    var played = false
}

@Composable
private fun HomeEntrance(index: Int, play: Boolean, content: @Composable () -> Unit) {
    val progress = remember { Animatable(if (play) 0f else 1f) }
    LaunchedEffect(play) {
        if (play) {
            kotlinx.coroutines.delay(index * 50L)
            progress.animateTo(1f, tween(350, easing = FastOutSlowInEasing))
        } else {
            progress.snapTo(1f)
        }
    }
    Box(
        modifier =
            Modifier.fillMaxWidth().graphicsLayer {
                alpha = progress.value
                translationY = (1f - progress.value) * 10.dp.toPx()
            },
    ) {
        content()
    }
}

/**
 * 首页大圆圈：今日跳过数字居中，底色和下面三个方块同一种卡片色，
 * 外圈细轨道线加绿色弧线只作装饰，不表示任何目标进度。
 * 点圆圈进动作记录，和原来点“今日跳过”去的是同一页。
 */
@Composable
private fun TodayCircle(
    circleSize: Dp,
    todayCount: Loadable<Int>,
    animationsEnabled: Boolean,
    onOpenActionLog: () -> Unit,
) {
    val countValue = (todayCount as? Loadable.Ready)?.value
    val actionLogLabel = stringResource(Res.string.action_log_open)
    val arcColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.outlineVariant

    var countTarget by remember {
        mutableIntStateOf(if (animationsEnabled) 0 else countValue ?: 0)
    }
    LaunchedEffect(countValue) {
        if (countValue != null) countTarget = countValue
    }
    val animatedCount by
        animateIntAsState(
            targetValue = countTarget,
            animationSpec =
                if (animationsEnabled) tween(700, easing = FastOutSlowInEasing) else snap(),
            label = "todayCount",
        )
    val countText = if (countValue == null) "—" else animatedCount.toString()

    var arcTarget by remember { mutableFloatStateOf(if (animationsEnabled) 0f else 1f) }
    LaunchedEffect(Unit) { arcTarget = 1f }
    val arcProgress by
        animateFloatAsState(
            targetValue = arcTarget,
            animationSpec =
                if (animationsEnabled) tween(900, easing = FastOutSlowInEasing) else snap(),
            label = "todayArc",
        )

    // 应用开着时又跳过一次：圆圈轻轻放大再回弹一次。
    val pulseScale = remember { Animatable(1f) }
    var previousCount by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(countValue) {
        val previous = previousCount
        if (animationsEnabled && previous != null && countValue != null && countValue > previous) {
            pulseScale.animateTo(1.03f, tween(120, easing = FastOutSlowInEasing))
            pulseScale.animateTo(1f, spring())
        }
        previousCount = countValue
    }

    // 圆圈内文字不跟系统字体放大，缩放最大按 1.1 倍算，避免压住绿弧。
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, minOf(density.fontScale, 1.1f))
    ) {
    Box(
        modifier =
            Modifier.size(circleSize)
                .graphicsLayer {
                    scaleX = pulseScale.value
                    scaleY = pulseScale.value
                }
                .glassSurface(CircleShape)
                .semantics(mergeDescendants = true) {
                    this.onClick(label = actionLogLabel, action = null)
                }
                .clickable(onClick = onOpenActionLog),
        contentAlignment = Alignment.Center,
    ) {
        // 绿弧宽 6dp、扫过 288°，起点 -100°，缺口在左上（按设计图）；
        // 底下先画一圈完整的 2dp 细轨道线。
        Canvas(modifier = Modifier.fillMaxSize().padding(6.dp)) {
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
            drawArc(
                color = arcColor,
                startAngle = -100f,
                sweepAngle = 288f * arcProgress,
                useCenter = false,
                style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        // 文字列宽 0.62D、几何居中于圆心；三行固定字号 13/60/14sp，
        // lineHeightStyle 上下裁剪，保证三行整体在圆心上下对称。
        val circleLineHeightStyle =
            LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.Both,
            )
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(circleSize * 0.62f),
        ) {
            Text(
                text = stringResource(Res.string.home_today_skipped_label),
                style = LocalTextStyle.current.copy(lineHeightStyle = circleLineHeightStyle),
                fontSize = 13.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                softWrap = false,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Text(
                text = countText,
                style = LocalTextStyle.current.copy(lineHeightStyle = circleLineHeightStyle),
                fontSize = 60.sp,
                lineHeight = 60.sp,
                // 一行显示、放不下自动缩小，绝不折行把各位数字叠起来。
                autoSize =
                    TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = 60.sp),
                maxLines = 1,
                softWrap = false,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(Res.string.home_today_skipped_unit),
                style = LocalTextStyle.current.copy(lineHeightStyle = circleLineHeightStyle),
                fontSize = 14.sp,
                lineHeight = 17.sp,
                maxLines = 1,
                softWrap = false,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
    }
}

/** 状态小胶囊：沿用原来的状态判断和颜色，运行中绿点缓慢呼吸。 */
@Composable
private fun StatusCapsule(
    status: String,
    serviceEnabled: Boolean,
    warning: Boolean,
    animationsEnabled: Boolean,
) {
    val dotColor =
        when {
            warning -> MaterialTheme.colorScheme.error
            serviceEnabled -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.outline
        }
    val breathing = animationsEnabled && serviceEnabled && !warning
    val transition = rememberInfiniteTransition(label = "statusDot")
    val dotAlpha by
        transition.animateFloat(
            initialValue = 1f,
            targetValue = if (breathing) 0.4f else 1f,
            animationSpec =
                infiniteRepeatable(
                    animation = tween(800, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
            label = "statusDotAlpha",
        )
    Row(
        modifier =
            Modifier.glassSurface(RoundedCornerShape(50))
                .padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier =
                Modifier.size(8.dp)
                    .alpha(if (breathing) dotAlpha else 1f)
                    .clip(CircleShape)
                    .background(dotColor),
        )
        Text(
            text = status,
            style = MaterialTheme.typography.bodyMedium,
            color =
                if (warning) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun dashboardPage(
    vm: HomeViewModel,
    todayCount: Loadable<Int>,
    last7Days: Loadable<List<Int>>,
    subscriptionsState: Loadable<SubsManageUiState>,
): ScaffoldExt {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    val appName = META.appName
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val platform = dashboardPlatformState()
    RefreshPermissions()
    val listenerEnabled = notificationListenerEnabled()
    val isRunning by observeVoiceNotifyRunning().collectAsStateWithLifecycle()
    val isSuspended by observeVoiceNotifySuspended().collectAsStateWithLifecycle()
    val batteryUnrestricted = ignoresBatteryOptimizations()
    val showRestrictionDetails by vm.showRestrictionDetails.collectAsStateWithLifecycle()
    if (showRestrictionDetails) {
        GkPermissionRestrictionDialog(
            privilegeAvailable = platform.privilegeAvailable,
            capabilities = platform.privilegeCapabilities,
            appRestrictions = platform.appRestrictions,
            onDismiss = { vm.setShowRestrictionDetails(false) },
            onPrivilege = { mainVm.navigator.navigate(PrivilegeServiceRoute) },
        )
    }
    val scroll = rememberColumnScrollState()
    ResetPageScrollOnRequest(vm.homeState, BottomNavItem.Dashboard, scroll::resetScrollAndAwait)
    val serviceSubtitleRes = platform.subtitle(store)
    val serviceSubtitle = stringResource(serviceSubtitleRes)
    val serviceWarning =
        serviceSubtitleRes == Res.string.a11y_fault ||
            serviceSubtitleRes == Res.string.a11y_unauthorized ||
            serviceSubtitleRes == Res.string.a11y_partially_disabled ||
            serviceSubtitleRes == Res.string.automation_unauthorized ||
            serviceSubtitleRes == Res.string.automation_partially_disabled
    val connected = platform.privilegeStatus == DashboardPrivilegeStatus.Connected
    val warningTitle =
        when {
            connected && platform.privilegeCapabilities?.restricted == true ->
                Res.string.adb_permission_restricted
            !connected && platform.restricted -> Res.string.app_permission_restricted
            else -> null
        }
    // Keep the outgoing text until the exit transition finishes.
    var retainedWarningTitle by remember { mutableStateOf(warningTitle) }
    if (warningTitle != null) retainedWarningTitle = warningTitle
    val openRestrictionDetails = stringResource(Res.string.restriction_details_open)
    val openListenerSettings = {
        if (host.openNotificationListenerSettings() == PlatformResult.Unsupported) {
            ToastUtils.show(Res.string.platform_action_unsupported.getSync())
        }
    }
    // 主无障碍服务只在工作模式选了“无障碍”时才要求：选了“自动化”时点击滑动走特权服务，
    // 系统还会自动关闭主无障碍服务（“当前应用使用自动化，无障碍将自动关闭”），
    // 所以自动化下无障碍那行不显示、也不计入未完成数。
    // 注意 a11yEnabled 只认主服务（标准/特权两个组件），自动化下的“伴生无障碍”
    // （SelectToSpeakServiceCompanion）是另一个服务，不算在这里。
    val automatorMode = AutomatorMode.entries.findOption(store.automatorMode)
    val a11yRequired = automatorMode == AutomatorMode.A11y
    val remainingPermissions =
        listOfNotNull(
                if (a11yRequired) platform.a11yEnabled else null,
                listenerEnabled,
                batteryUnrestricted,
            )
            .count { !it }
    // 首页订阅行只显示开着的订阅；多个开着时优先取 667；
    // 一个都没开着时不显示订阅行。
    val enabledSubItems = subscriptionsState.value?.subItems?.filter { it.enable }.orEmpty()
    val heroSubItem =
        enabledSubItems.firstOrNull { it.id == 667L } ?: enabledSubItems.firstOrNull()
    val heroSubRaw = heroSubItem?.let { subscriptionsState.value?.subscriptions?.get(it.id) }
    return ScaffoldExt(
        BottomNavItem.Dashboard,
        modifier = Modifier.gkTopAppBarScroll(scroll.scrollBehavior),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scroll.scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                title = {
                    Text(
                        text = appName,
                        style =
                            TextStyle(
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Black,
                                fontStyle = FontStyle.Italic,
                                brush =
                                    Brush.horizontalGradient(
                                        if (LocalDarkTheme.current) {
                                            listOf(Color(0xFF86EFAC), Color(0xFF22C55E))
                                        } else {
                                            listOf(Color(0xFF22C55E), Color(0xFF14532D))
                                        },
                                    ),
                                shadow =
                                    Shadow(
                                        color =
                                            if (LocalDarkTheme.current) {
                                                Color(0xFF86EFAC).copy(alpha = 0.4f)
                                            } else {
                                                Color(0xFF22C55E).copy(alpha = 0.35f)
                                            },
                                        offset = Offset(0f, 2f),
                                        blurRadius = 8f,
                                    ),
                            ),
                        modifier = Modifier.padding(end = 4.dp),
                    )
                },
                actions = {
                    TextButton(
                        onClick = { SystemActionFeedback.openExternal(AppLinks.OfficialSite) },
                    ) {
                        Text(
                            text = stringResource(Res.string.official_website),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
            )
        },
    ) { padding ->
        val callDndSnapshot by callDndStateFlow().collectAsStateWithLifecycle()
        val animationsEnabled = remember(host) { host.animationsEnabled() }
        val playEntrance =
            remember { animationsEnabled && !HomeEntranceState.played }
        LaunchedEffect(Unit) { HomeEntranceState.played = true }
        var refreshing by remember { mutableStateOf(false) }
        val refreshScope = rememberCoroutineScope()
        val onRefresh = {
            if (!refreshing) {
                refreshing = true
                refreshScope.launch {
                    try {
                        vm.refreshSubscriptions()
                    } finally {
                        refreshing = false
                    }
                }
            }
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().then(Modifier.glassBackdrop()).padding(padding),
        ) {
            // 首页按设计图固定尺寸从上往下排，不用 SpaceEvenly、不用百分比。
            // 整个内容区字体缩放最大按 1.1 倍；仍然放不下时按顺序一点点省：
            // 圆圈 176→150、柱子 56→40、块间距 14→8、
            // 隐藏工作模式小字、隐藏说明行；都省完才允许滚动。
            // 方块高度按内容撑高（最小 140dp），不能缩、不能小于内容需要的高度。
            // 近 7 天卡片绝不隐藏，最后一行距底部导航至少 12dp。
            val availHeight = maxHeight
            val contentWidth = minOf(maxWidth - 40.dp, 480.dp)
            val systemDensity = LocalDensity.current
            val fontScale = minOf(systemDensity.fontScale, 1.1f)
            val showBanner =
                callDndSnapshot.state == CallDndFeatureState.On ||
                    callDndSnapshot.state == CallDndFeatureState.PendingRestore
            // 条件块（来电提示条、权限卡、警告卡）出现时排在圆圈上方，
            // 高度估算含各自下面的 14dp 间距。
            val optionalHeight =
                (if (showBanner) 68.dp + 14.dp else 0.dp) +
                    (if (remainingPermissions > 0) 88.dp + 14.dp else 0.dp) +
                    (if (warningTitle != null) 104.dp + 14.dp else 0.dp)
            // 说明行平衡换行后的行数估算：中文按 13dp 一字、西文按 6.5dp 一字，
            // 可用宽为内容宽减左右各 24dp 内边距，英文长文案也不会低估高度。
            val hintText = stringResource(Res.string.home_call_dnd_hint_line)
            val hintTextWidth =
                hintText.sumOf { if (it.code > 0x2E7F) 13.0 else 6.5 } * fontScale
            val hintLines =
                kotlin.math.ceil(hintTextWidth / (contentWidth.value - 48f).coerceAtLeast(1f))
                    .toInt()
                    .coerceAtLeast(1)
            val hintHeight = 19.5.dp * fontScale * hintLines
            val capsuleHeight = 14.dp + 20.dp * fontScale
            // 固定尺寸总高：上边距 12 + 圆圈 + 10 + 胶囊 + 间距 + 近 7 天卡
            // （上 12 + 标题行 + 8 + 柱子 + 8 + 星期行 + 下 10）+ 间距 + 方块
            // + 说明行 + 间距 + 信息条 52 + 小字 + 底部 12。
            fun totalHeight(
                circle: Dp,
                square: Dp,
                bar: Dp,
                gap: Dp,
                showHint: Boolean,
                showWorkHint: Boolean,
            ): Dp =
                optionalHeight +
                    12.dp +
                    circle +
                    10.dp +
                    capsuleHeight +
                    gap +
                    (38.dp + bar + 30.dp * fontScale) +
                    gap +
                    square +
                    (if (showHint) 10.dp + hintHeight else 0.dp) +
                    gap +
                    52.dp +
                    (if (showWorkHint) 8.dp + 16.dp * fontScale else 0.dp) +
                    12.dp
            // 方块高度估算按内容实际需要算：内边距 24 + 图标 32 + 间距 6
            // + 标题行 18 + 间距 2 + 状态行 15 + 开关上方至少 8 + 开关 26，
            // 文字行随字体缩放（封顶 1.1 倍），最小 140dp。
            val squareHeight =
                maxOf(140.dp, 98.dp + 33.dp * fontScale)
            var circleSize = 176.dp
            var barHeight = 56.dp
            var blockGap = 14.dp
            var showHintLine = callDndSnapshot.state == CallDndFeatureState.Off
            var showWorkHint = automatorMode == AutomatorMode.A11y
            fun fits() =
                totalHeight(circleSize, squareHeight, barHeight, blockGap, showHintLine, showWorkHint) <=
                    availHeight
            // a. 圆圈 176 缩到 150，每次 8dp，只省够为止。
            while (!fits() && circleSize > 150.dp) {
                circleSize = maxOf(150.dp, circleSize - 8.dp)
            }
            // b. 近 7 天柱子高度 56 缩到 40，每次 4dp。
            while (!fits() && barHeight > 40.dp) {
                barHeight = maxOf(40.dp, barHeight - 4.dp)
            }
            // c. 各块间距 14 缩到 8，每次 1dp。
            while (!fits() && blockGap > 8.dp) {
                blockGap = maxOf(8.dp, blockGap - 1.dp)
            }
            // d. 隐藏信息条下面的小字。
            if (!fits()) showWorkHint = false
            // e. 隐藏方块下面的说明行。
            if (!fits()) showHintLine = false
            val scrollable = !fits()

            val content: @Composable () -> Unit = {
              // 整个首页内容区字体缩放最大按 1.1 倍。
              CompositionLocalProvider(
                  LocalDensity provides Density(systemDensity.density, fontScale)
              ) {
                Box(
                    Modifier.fillMaxSize().padding(horizontal = 20.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        Modifier.widthIn(max = 480.dp)
                            .fillMaxWidth()
                            .then(
                                if (scrollable) {
                                    Modifier.verticalScroll(rememberScrollState())
                                } else {
                                    Modifier.fillMaxSize()
                                },
                            ),
                        // 固定尺寸从上往下排，各块间距用 Spacer 写死。
                    ) {
                        Spacer(Modifier.height(12.dp))
                        if (showBanner) {
                            Card(
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .clickable { mainVm.navigator.navigate(CallDndRoute) },
                                shape = MaterialTheme.shapes.large,
                                colors =
                                    CardDefaults.cardColors(
                                        containerColor =
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                    ),
                            ) {
                                Text(
                                    text =
                                        if (callDndSnapshot.state == CallDndFeatureState.On) {
                                            stringResource(Res.string.call_dnd_home_banner_on)
                                        } else {
                                            stringResource(
                                                Res.string.call_dnd_home_banner_pending,
                                                callDndSimLabel(callDndSnapshot),
                                            )
                                        },
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                        }
                        // 权限没齐时权限卡继续放在标题下面、大圆圈上面，逻辑不变。
                        if (remainingPermissions > 0) {
                            PermissionGuideCard(
                                remainingPermissions = remainingPermissions,
                                onClick = { mainVm.navigator.navigate(PermissionSetupRoute) },
                            )
                            Spacer(Modifier.height(14.dp))
                        }
                        if (warningTitle != null) AnimatedVisibility(
                            visible = warningTitle != null,
                            enter = expandVertically(expandFrom = Alignment.Top),
                            exit = shrinkVertically(shrinkTowards = Alignment.Top),
                        ) {
                            DashboardWarningCard(
                                title = stringResource(requireNotNull(retainedWarningTitle)),
                                description =
                                    stringResource(
                                        if (retainedWarningTitle == Res.string.adb_permission_restricted)
                                            Res.string.adb_restricted_privilege_notice
                                        else Res.string.permission_restricted_privilege_notice,
                                    ),
                                onClickLabel = openRestrictionDetails,
                                onClick = { vm.setShowRestrictionDetails(true) },
                            )
                        }
                        if (warningTitle != null) Spacer(Modifier.height(14.dp))
                        // 圆圈块：圆圈 + 状态胶囊，内部间距 10dp。
                        HomeEntrance(index = 0, play = playEntrance) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                TodayCircle(
                                    circleSize = circleSize,
                                    todayCount = todayCount,
                                    animationsEnabled = animationsEnabled,
                                    onOpenActionLog = {
                                        mainVm.navigator.navigate(ActionLogRoute())
                                    },
                                )
                                StatusCapsule(
                                    status = serviceSubtitle,
                                    serviceEnabled = platform.serviceEnabled,
                                    warning = serviceWarning,
                                    animationsEnabled = animationsEnabled,
                                )
                            }
                        }
                        Spacer(Modifier.height(blockGap))
                        // 近 7 天卡片固定显示，放不下也不隐藏。
                        HomeEntrance(index = 1, play = playEntrance) {
                            Last7DaysCard(
                                last7Days = last7Days,
                                heroSubItem = heroSubItem,
                                heroSubRaw = heroSubRaw,
                                barHeight = barHeight,
                            )
                        }
                        Spacer(Modifier.height(blockGap))
                        // 三个方块 + 说明行，内部间距 10dp。
                        HomeEntrance(index = 2, play = playEntrance) {
                          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            // 方块不写死高度：Row 按最高的那块撑高，三块一样高，
                            // 每块最小 140dp，开关永远压不到状态文字。
                            Row(
                                Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                // 跳广告：警告状态压缩成短文案用警告色显示，不丢原来的提示。
                                val skipStatus: Pair<String, Color?> =
                                    when {
                                        platform.serviceEnabled ->
                                            stringResource(Res.string.home_status_on) to null
                                        serviceWarning ->
                                            serviceSubtitle to MaterialTheme.colorScheme.error
                                        else ->
                                            stringResource(Res.string.home_status_off) to null
                                    }
                                FeatureSquare(
                                    modifier = Modifier.weight(1f),
                                    imageVector = GkIcons.SkipNext,
                                    title = stringResource(Res.string.skip_ads_title),
                                    status = skipStatus.first,
                                    statusColor = skipStatus.second,
                                    animationsEnabled = animationsEnabled,
                                    checked = platform.serviceEnabled,
                                    onCheckedChange = { enabled ->
                                        when (
                                            val route =
                                                platform.authorizationRoute(
                                                    enabled,
                                                    store,
                                                )
                                        ) {
                                            PrivilegeServiceRoute ->
                                                vm.setShowRestrictionDetails(true)
                                            null -> switchAutomator()
                                            else -> mainVm.navigator.navigate(route)
                                        }
                                    },
                                )
                                // 通知朗读：未授权、已暂停是警告，压缩成短文案用警告色显示。
                                val voiceStatus: Pair<String, Color?> =
                                    when {
                                        !listenerEnabled ->
                                            stringResource(Res.string.home_status_unauthorized) to
                                                MaterialTheme.colorScheme.error
                                        isSuspended && isRunning ->
                                            stringResource(Res.string.home_status_paused) to
                                                MaterialTheme.colorScheme.error
                                        isRunning ->
                                            stringResource(Res.string.home_status_running) to null
                                        else ->
                                            stringResource(Res.string.home_status_starting) to null
                                    }
                                FeatureSquare(
                                    modifier = Modifier.weight(1f),
                                    imageVector = GkIcons.VolumeUp,
                                    title = stringResource(Res.string.voice_notify_title),
                                    status = voiceStatus.first,
                                    statusColor = voiceStatus.second,
                                    animationsEnabled = animationsEnabled,
                                    checked = listenerEnabled && isRunning && !isSuspended,
                                    onCheckedChange = {
                                        if (!listenerEnabled) {
                                            openListenerSettings()
                                        } else if (!isRunning) {
                                            ToastUtils.show(
                                                Res.string.voice_notify_status_starting.getSync(),
                                            )
                                        } else if (
                                            toggleVoiceNotifySuspend() ==
                                                PlatformResult.Unsupported
                                        ) {
                                            ToastUtils.show(
                                                Res.string.platform_action_unsupported.getSync(),
                                            )
                                        }
                                    },
                                )
                                CallDndSquare(
                                    modifier = Modifier.weight(1f),
                                    snapshot = callDndSnapshot,
                                    animationsEnabled = animationsEnabled,
                                    onClick = { mainVm.navigator.navigate(CallDndRoute) },
                                )
                            }
                            if (showHintLine) {
                                // 说明行居中、左右各留 24dp，平衡换行，
                                // 不让最后一行只剩几个字。
                                Text(
                                    text = hintText,
                                    style =
                                        LocalTextStyle.current.copy(
                                            lineBreak = LineBreak.Heading,
                                        ),
                                    fontSize = 13.sp,
                                    lineHeight = 19.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .padding(horizontal = 24.dp),
                                )
                            }
                          }
                        }
                        Spacer(Modifier.height(blockGap))
                        // 信息条 + 工作模式小字，内部间距 8dp。
                        HomeEntrance(index = 3, play = playEntrance) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                PermissionWorkModeBar(
                                    permissionsReady = remainingPermissions == 0,
                                    automatorMode = automatorMode,
                                    onOpenPermissions = {
                                        mainVm.navigator.navigate(PermissionSetupRoute)
                                    },
                                    onOpenWorkMode = {
                                        mainVm.navigator.navigate(WorkModeRoute)
                                    },
                                )
                                if (showWorkHint) {
                                    Text(
                                        text =
                                            stringResource(Res.string.home_work_mode_a11y_hint),
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                        // 最后一行距底部导航至少 12dp。
                        Spacer(Modifier.height(12.dp))
                    }
                }
              }
            }
            // 手动更新订阅规则的函数已有（HomeViewModel.refreshSubscriptions），加下拉刷新；
            // 系统关闭动画时不加，免得刷新指示器还在动。
            if (animationsEnabled) {
                GkPullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    content()
                }
            } else {
                content()
            }
        }
    }
}

/** 订阅更新状态那段：沿用原来首页那行的数据和判断，没开订阅或快照缺失时不显示。 */
@Composable
private fun subsUpdatePart(
    heroSubItem: li.gkd.db.SubsItem?,
    heroSubRaw: li.gkd.app.subscription.RawSubscription?,
): String? {
    // 快照缺失时不显示裸 id：667 有固定名可以显示，其余订阅等快照回来再显示。
    if (heroSubItem == null || (heroSubItem.id != 667L && heroSubRaw == null)) return null
    return subsDisplayName(heroSubItem.id, heroSubRaw) + " " + subsUpdateText(heroSubItem.mtime)
}

/**
 * 近 7 天卡片：数据来自 action_log 的 ctime 按天统计，
 * 柱高按 7 天最大值等比，今天最右边亮绿色，其余暗绿色。
 */
@Composable
private fun Last7DaysCard(
    last7Days: Loadable<List<Int>>,
    heroSubItem: li.gkd.db.SubsItem?,
    heroSubRaw: li.gkd.app.subscription.RawSubscription?,
    barHeight: Dp,
) {
    val counts = (last7Days as? Loadable.Ready)?.value ?: List(7) { 0 }
    val maxCount = counts.maxOrNull() ?: 0
    val weekdayLabels =
        listOf(
            Res.string.home_weekday_1,
            Res.string.home_weekday_2,
            Res.string.home_weekday_3,
            Res.string.home_weekday_4,
            Res.string.home_weekday_5,
            Res.string.home_weekday_6,
            Res.string.home_weekday_7,
        )
    val today = LocalDate.now()
    val rightParts =
        listOfNotNull(
            stringResource(Res.string.home_last_7_days_total, counts.sum().toString()),
            subsUpdatePart(heroSubItem, heroSubRaw),
        )
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(Res.string.home_last_7_days),
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = rightParts.joinToString(" · "),
                    fontSize = 13.sp,
                    autoSize =
                        TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 13.sp),
                    lineHeight = 16.sp,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.End,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().height(barHeight),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                counts.forEachIndexed { index, count ->
                    val isToday = index == counts.lastIndex
                    val fraction = if (maxCount > 0) count.toFloat() / maxCount else 0f
                    Box(
                        modifier = Modifier.weight(1f).fillMaxSize(),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Box(
                            modifier =
                                Modifier.width(18.dp)
                                    .height((barHeight * fraction).coerceAtLeast(4.dp))
                                    .clip(
                                        RoundedCornerShape(
                                            topStart = 4.dp,
                                            topEnd = 4.dp,
                                            bottomStart = 2.dp,
                                            bottomEnd = 2.dp,
                                        ),
                                    )
                                    .background(
                                        if (isToday) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                        },
                                    ),
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                counts.forEachIndexed { index, _ ->
                    val date = today.minusDays((counts.lastIndex - index).toLong())
                    val isToday = index == counts.lastIndex
                    Text(
                        text = stringResource(weekdayLabels[date.dayOfWeek.value - 1]),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                        color =
                            if (isToday) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun DashboardWarningCard(
    title: String,
    description: String,
    onClickLabel: String,
    onClick: () -> Unit,
) {
    Card(
        modifier =
            Modifier.fillMaxWidth().semantics(
                mergeDescendants = true,
            ) {
                onClick(label = onClickLabel, action = null)
            },
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(itemVerticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GkIcon(GkIcons.WarningAmber)
                    Text(title, style = MaterialTheme.typography.titleMedium)
                }
                Text(description, style = MaterialTheme.typography.bodyMedium)
            }
            GkIcon(GkIcons.KeyboardArrowRight)
        }
    }
}

/** 三个等宽方块共用的外壳：图标、标题、短状态文字，底部放控件。 */
@Composable
private fun FeatureSquareShell(
    modifier: Modifier,
    imageVector: ImageVector,
    title: String,
    status: String,
    statusColor: Color?,
    animationsEnabled: Boolean,
    onClick: () -> Unit,
    bottom: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by
        animateFloatAsState(
            targetValue = if (animationsEnabled && pressed) 0.97f else 1f,
            animationSpec = if (animationsEnabled) spring() else snap(),
            label = "squarePress",
        )
    Card(
        modifier =
            modifier.fillMaxHeight().heightIn(min = 140.dp)
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .semantics(mergeDescendants = true) {
                    this.onClick(label = title, action = null)
                },
        shape = RoundedCornerShape(20.dp),
        colors = homeCardColors,
        border = homeCardBorder,
        interactionSource = interactionSource,
        onClick = onClick,
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            // 图标连底色圆圈共 32dp：内边距 4dp + 图标 24dp。
            GkIcon(
                imageVector = imageVector,
                modifier =
                    Modifier.clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(4.dp)
                        .size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
                contentDescription = null,
            )
            Spacer(Modifier.height(6.dp))
            // 标题一行，放不下自动缩小，绝不截断。
            Text(
                text = title,
                fontSize = 15.sp,
                autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 15.sp),
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = status,
                fontSize = 12.sp,
                autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 12.sp),
                lineHeight = 15.sp,
                maxLines = 1,
                softWrap = false,
                color = statusColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 开关和状态文字之间至少留 8dp，剩余空间把开关顶到最底部，永远不重叠。
            Spacer(Modifier.height(8.dp))
            Spacer(modifier = Modifier.weight(1f))
            bottom()
        }
    }
}

/** 跳广告、通知朗读方块：底部是开关，行为和原来的开关一样。 */
@Composable
private fun FeatureSquare(
    modifier: Modifier,
    imageVector: ImageVector,
    title: String,
    status: String,
    statusColor: Color?,
    animationsEnabled: Boolean,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    FeatureSquareShell(
        modifier = modifier,
        imageVector = imageVector,
        title = title,
        status = status,
        statusColor = statusColor,
        animationsEnabled = animationsEnabled,
        onClick = { onCheckedChange(!checked) },
    ) {
        // 开关占 44×26dp：Material 开关本体 52×32dp，缩放贴合设计尺寸。
        Box(Modifier.size(width = 44.dp, height = 26.dp), contentAlignment = Alignment.Center) {
            GkSwitch(
                checked = checked,
                onCheckedChange = null,
                modifier =
                    Modifier.graphicsLayer {
                        scaleX = 44f / 52f
                        scaleY = 26f / 32f
                    },
            )
        }
    }
}

/** 来电免打扰方块：整块进入功能页，不放开关，底部显示“去设置 ›”。 */
@Composable
private fun CallDndSquare(
    modifier: Modifier,
    snapshot: CallDndUiSnapshot,
    animationsEnabled: Boolean,
    onClick: () -> Unit,
) {
    val status: Pair<String, Color?> =
        when (snapshot.state) {
            CallDndFeatureState.On ->
                stringResource(Res.string.home_status_on) to
                    MaterialTheme.colorScheme.primary
            CallDndFeatureState.PendingRestore ->
                stringResource(Res.string.home_call_dnd_pending) to
                    MaterialTheme.colorScheme.error
            else -> stringResource(Res.string.home_status_off) to null
        }
    FeatureSquareShell(
        modifier = modifier,
        imageVector = GkIcons.PhoneDisabled,
        title = stringResource(Res.string.call_dnd_title),
        status = status.first,
        statusColor = status.second,
        animationsEnabled = animationsEnabled,
        onClick = onClick,
    ) {
        Text(
            text = stringResource(Res.string.home_go_settings),
            fontSize = 13.sp,
            lineHeight = 16.sp,
            maxLines = 1,
            softWrap = false,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** 首页权限卡：权限没齐时标题“第一步：开启权限”、副标题“还差 N 项，点这里一步步开启”，点开进引导页。 */
@Composable
private fun PermissionGuideCard(
    remainingPermissions: Int,
    onClick: () -> Unit,
) {
    val label = stringResource(Res.string.home_permissions_first_step)
    Card(
        modifier =
            Modifier.fillMaxWidth().semantics {
                this.onClick(label = label, action = null)
            },
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
        onClick = onClick,
    ) {
        IconTextCard(imageVector = GkIcons.VerifiedUser) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text =
                        stringResource(
                            Res.string.home_permissions_remaining_prompt,
                            remainingPermissions.toString(),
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

/**
 * 横向信息条：左右两格中间细分隔线，左格权限状态（没齐时点击进权限引导），
 * 右格工作模式（点击进工作模式页）。
 */
@Composable
private fun PermissionWorkModeBar(
    permissionsReady: Boolean,
    automatorMode: AutomatorMode,
    onOpenPermissions: () -> Unit,
    onOpenWorkMode: () -> Unit,
) {
    val modeName =
        stringResource(
            if (automatorMode == AutomatorMode.Automation) Res.string.home_work_mode_automation
            else Res.string.home_work_mode_a11y_short,
        )
    val workModeText = stringResource(Res.string.work_mode_title) + " · " + modeName + " ›"
    Card(
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(18.dp),
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier.weight(1f)
                        .fillMaxSize()
                        .clickable(onClick = onOpenPermissions),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text =
                        if (permissionsReady) {
                            "✓ " + stringResource(Res.string.home_permissions_ready)
                        } else {
                            stringResource(Res.string.home_permissions_not_ready)
                        },
                    fontSize = 14.sp,
                    autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 14.sp),
                    color =
                        if (permissionsReady) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Box(
                modifier =
                    Modifier.width(1.dp)
                        .height(28.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
            )
            Box(
                modifier =
                    Modifier.weight(1f)
                        .fillMaxSize()
                        .clickable(onClick = onOpenWorkMode),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = workModeText,
                    fontSize = 14.sp,
                    autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = 14.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/** Banner label from the recorded slots, falling back to the choice. */
@Composable
private fun callDndSimLabel(snapshot: CallDndUiSnapshot): String =
    when (snapshot.activeSlots.distinct().sorted()) {
        listOf(0) -> stringResource(Res.string.call_dnd_sim_1)
        listOf(1) -> stringResource(Res.string.call_dnd_sim_2)
        listOf(0, 1) -> stringResource(Res.string.call_dnd_sim_both)
        emptyList<Int>() ->
            stringResource(
                when (snapshot.simSelection) {
                    CallDndSimSelection.Sim1 -> Res.string.call_dnd_sim_1
                    CallDndSimSelection.Sim2 -> Res.string.call_dnd_sim_2
                    CallDndSimSelection.Both -> Res.string.call_dnd_sim_both
                },
            )
        else -> {
            val labels = mutableListOf<String>()
            for (slot in snapshot.activeSlots.distinct().sorted()) {
                labels +=
                    stringResource(Res.string.call_dnd_sim_number, (slot + 1).toString())
            }
            labels.joinToString("、")
        }
    }

@Composable
private fun IconTextCard(
    imageVector: ImageVector,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(itemVerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GkIcon(
            imageVector = imageVector,
            modifier =
                Modifier.clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(8.dp)
                    .size(24.dp),
            tint = MaterialTheme.colorScheme.primary,
            contentDescription = null,
        )
        Spacer(modifier = Modifier.width(itemHorizontalPadding))
        content()
    }
}
