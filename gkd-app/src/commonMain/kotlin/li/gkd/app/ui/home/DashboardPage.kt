package li.gkd.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import li.gkd.app.ui.component.GlassSurface
import li.gkd.app.ui.component.glassDividerColor
import li.gkd.app.ui.component.glassSurface
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPermissionRestrictionDialog
import li.gkd.app.ui.component.showSubscriptionUpdateResult
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.rememberColumnScrollState
import li.gkd.app.ui.navigation.ActionLogRoute
import li.gkd.app.ui.navigation.CallDndRoute
import li.gkd.app.ui.navigation.CarrierQuietRoute
import li.gkd.app.ui.navigation.IslandRoute
import li.gkd.app.ui.navigation.PermissionSetupRoute
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.navigation.WorkModeRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.animationsEnabled
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.ui.platform.islandOverlayGranted
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeIslandEnabled
import li.gkd.app.ui.platform.observeSpeakRunning
import li.gkd.app.ui.platform.observeSpeakMasterEnabled
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.switchAutomator
import li.gkd.app.ui.platform.requestSpeakRebindManual
import li.gkd.app.ui.platform.toggleSpeakMaster
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.ui.settings.CallDndUiSnapshot
import li.gkd.app.ui.settings.CarrierQuietUiSnapshot
import li.gkd.app.ui.settings.callDndStateFlow
import li.gkd.app.ui.settings.carrierQuietStateFlow
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.app.ui.subscription.SubsManageUiState
import li.gkd.app.util.ToastUtils
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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
    val isRunning by observeSpeakRunning().collectAsStateWithLifecycle()
    val masterEnabled by observeSpeakMasterEnabled().collectAsStateWithLifecycle()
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
        serviceSubtitleRes == Res.string.a11y_killed_by_system ||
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
    val subsUpdateStates by SubscriptionRepository.updateStates.collectAsStateWithLifecycle()
    // 首页订阅行只看 hero 订阅自己的更新状态，不串别条的成败和时间。
    val subsUpdateState = heroSubItem?.let { subsUpdateStates[it.id] }
        ?: SubscriptionRepository.UpdateState()
    return ScaffoldExt(
        BottomNavItem.Dashboard,
        topBar = {
            // 标题栏固定常显：左 DustSkip、右官方网站，不随内容滚动折叠。
            GkTopAppBar(
                canScroll = false,
                scrollBehavior = scroll.scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = dialogFillColor.copy(alpha = 0.94f),
                    ),
                title = {
                    Text(
                        text = appName,
                        fontFamily = FontFamily.Serif,
                        fontSize = 28.sp,
                        lineHeight = 34.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                },
                actions = {
                    // 触控区高 48dp，胶囊本身样子不变。
                    Box(
                        modifier =
                            Modifier.padding(end = 16.dp)
                                .height(48.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    SystemActionFeedback.openExternal(AppLinks.OfficialSite)
                                },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier =
                                Modifier.glassSurface(RoundedCornerShape(999.dp))
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = stringResource(Res.string.official_website),
                                fontSize = 15.sp,
                                lineHeight = 19.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        val callDndSnapshot by callDndStateFlow().collectAsStateWithLifecycle()
        val carrierQuietSnapshot by carrierQuietStateFlow()
            .collectAsStateWithLifecycle()
        val islandEnabled by observeIslandEnabled()
            .collectAsStateWithLifecycle()
        val animationsEnabled = remember(host) { host.animationsEnabled() }
        val playEntrance =
            remember { animationsEnabled && !HomeEntranceState.played }
        LaunchedEffect(Unit) { HomeEntranceState.played = true }
        var refreshing by remember { mutableStateOf(false) }
        val refreshScope = rememberCoroutineScope()
        val onRefresh = { retryId: Long? ->
            if (!refreshing) {
                refreshing = true
                refreshScope.launch {
                    try {
                        val result = retryId?.let { vm.refreshSubscription(it) }
                            ?: vm.refreshSubscriptions()
                        refreshing = false
                        mainVm.dialogRequests.showSubscriptionUpdateResult(result)
                    } finally {
                        refreshing = false
                    }
                }
            }
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().then(Modifier.glassBackdrop()).padding(padding),
        ) {
            // 首页紧凑列表：主卡、功能列表、胶囊三块从上往下排，
            // 三份空隙初始 10/12/12dp，功能行最小高度 62dp；
            // 放不下先把空隙缩到 10，再隐藏工作模式小字。
            // 内容区无条件可滚动（见下面 Column），高度估算只决定
            // 空隙和小字显隐，估算不准也只会滚动，不会裁掉底部胶囊。
            // 整个内容区字体缩放最大按 1.3 倍：首页是固定版式，
            // 不封顶大字号会把圆圈和功能行撑变形；其它页不封顶，
            // 1.3 是版式和大字号可读之间的取舍（原 1.1 太小）。
            val availHeight = maxHeight
            val systemDensity = LocalDensity.current
            val fontScale = minOf(systemDensity.fontScale, 1.3f)
            val showBanner =
                callDndSnapshot.state == CallDndFeatureState.On ||
                    callDndSnapshot.state == CallDndFeatureState.PendingRestore
            // 条件块（来电提示条、权限卡、警告卡）排在圆圈下面、功能列表上面，
            // 圆圈位置和比例不被提醒挤动；全完成时一块都不显示。
            // 高度估算含各自下面的 10dp 间距，放不下整页滚动。
            val optionalHeight =
                (if (showBanner) 56.dp + 10.dp else 0.dp) +
                    (if (remainingPermissions > 0) 76.dp + 10.dp else 0.dp) +
                    (if (warningTitle != null) 92.dp + 10.dp else 0.dp)
            // 主卡高估算（圆圈 + 省时行 + 状态行）：宁可多算，
            // 估算只影响空隙分配，实际放不下会滚动，不裁内容。
            val mainCardHeight = 252.dp + 30.dp * fontScale
            val rowMinHeight = 62.dp
            var gapTop = 10.dp
            var gapMiddle = 12.dp
            var gapBottom = 12.dp
            var showWorkHint = automatorMode == AutomatorMode.A11y
            fun totalHeight(): Dp =
                optionalHeight +
                    gapTop +
                    mainCardHeight +
                    gapMiddle +
                    (rowMinHeight * 5 + 4.dp) +
                    gapBottom +
                    76.dp +
                    12.dp +
                    48.dp +
                    (if (showWorkHint) 8.dp + 16.dp * fontScale else 0.dp) +
                    12.dp
            fun fits() = totalHeight() <= availHeight - 16.dp
            // a. 三份空隙一点点缩到 10dp。
            while (!fits() && (gapTop > 10.dp || gapMiddle > 10.dp || gapBottom > 10.dp)) {
                if (gapTop > 10.dp) gapTop = maxOf(10.dp, gapTop - 1.dp)
                if (gapMiddle > 10.dp) gapMiddle = maxOf(10.dp, gapMiddle - 1.dp)
                if (gapBottom > 10.dp) gapBottom = maxOf(10.dp, gapBottom - 1.dp)
            }
            // b. 隐藏工作模式小字。
            if (!fits()) showWorkHint = false
            val scrollable = !fits()
            if (!scrollable) {
                // 卡片拉近：多余高度先给顶部最多 18dp；高屏还剩很多时
                // 再把剩余的一半也给顶部，整块大致居中，
                // 不把卡片彼此撑远，也不让底部留一整块空白。
                val extra = availHeight - totalHeight()
                if (extra > 0.dp) {
                    gapTop += minOf(extra, 18.dp) + maxOf(0.dp, extra - 18.dp) / 2
                }
            }

            val content: @Composable () -> Unit = {
              // 整个首页内容区字体缩放最大按 1.3 倍。
              CompositionLocalProvider(
                  LocalDensity provides Density(systemDensity.density, fontScale)
              ) {
                Box(
                    Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        Modifier.widthIn(max = 480.dp)
                            .fillMaxWidth()
                            // 无条件可滚动 + 至少一屏高：实际高度超过估算时
                            // 滚动看全，底部胶囊永不被裁；放得下时样子不变。
                            .verticalScroll(rememberScrollState())
                            .heightIn(min = availHeight),
                    ) {
                        Spacer(Modifier.height(gapTop))
                        // 主卡：状态、订阅、今日跳过和省下的时间。
                        HomeEntrance(index = 0, play = playEntrance) {
                            HomeMainCard(
                                status = serviceSubtitle,
                                serviceEnabled = platform.serviceEnabled,
                                warning = serviceWarning,
                                animationsEnabled = animationsEnabled,
                                subscriptionLine =
                                    subsUpdatePart(
                                        heroSubItem,
                                        heroSubRaw,
                                        subsUpdateState,
                                        if (subsUpdateState.status ==
                                            SubscriptionRepository.UpdateStatus.Success
                                        ) {
                                            subsUpdateState.atMillis
                                        } else {
                                            0L
                                        },
                                        store.lastSubsUpdateSuccessAt,
                                    ),
                                subscriptionFailed =
                                    subsUpdateCanRetry(subsUpdateState),
                                onSubscriptionClick =
                                    if (subsUpdateCanRetry(subsUpdateState)) {
                                        { onRefresh(heroSubItem?.id) }
                                    } else {
                                        null
                                    },
                                todayCount = todayCount,
                                onOpenActionLog = {
                                    mainVm.navigator.navigate(ActionLogRoute())
                                },
                            )
                        }
                        Spacer(Modifier.height(gapMiddle))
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
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        // 权限没齐时权限卡在圆圈下面，点开进引导页，逻辑不变。
                        if (remainingPermissions > 0) {
                            PermissionGuideCard(
                                remainingPermissions = remainingPermissions,
                                onClick = { mainVm.navigator.navigate(PermissionSetupRoute) },
                            )
                            Spacer(Modifier.height(10.dp))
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
                        if (warningTitle != null) Spacer(Modifier.height(10.dp))
                        // 功能列表：五个功能一行一个。
                        HomeEntrance(index = 1, play = playEntrance) {
                            HomeFeatureList(
                                rowMinHeight = rowMinHeight,
                                animationsEnabled = animationsEnabled,
                                skipStatus =
                                    when {
                                        // 规则匹配关着时跳广告实际不工作，状态行必须说清，
                                        // 不能只显示已开启。
                                        platform.serviceEnabled && !store.enableMatch ->
                                            stringResource(Res.string.rule_matching_paused) to
                                                MaterialTheme.colorScheme.error
                                        platform.serviceEnabled ->
                                            stringResource(
                                                if (automatorMode == AutomatorMode.Automation)
                                                    Res.string.skip_ads_automation_enabled
                                                else Res.string.skip_ads_enabled
                                            ) to null
                                        serviceWarning ->
                                            serviceSubtitle to MaterialTheme.colorScheme.error
                                        else ->
                                            stringResource(Res.string.skip_ads_disabled) to null
                                    },
                                skipChecked = platform.serviceEnabled,
                                onSkipChange = { enabled ->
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
                                voiceStatus =
                                    when {
                                        !listenerEnabled ->
                                            stringResource(Res.string.home_status_unauthorized) to
                                                MaterialTheme.colorScheme.error
                                        !masterEnabled && isRunning ->
                                            stringResource(Res.string.home_status_paused) to
                                                MaterialTheme.colorScheme.error
                                        isRunning ->
                                            stringResource(
                                                Res.string.home_voice_status_running
                                            ) to null
                                        else ->
                                            stringResource(
                                                Res.string.home_voice_status_off
                                            ) to null
                                    },
                                voiceChecked = listenerEnabled && isRunning && masterEnabled,
                                onVoiceChange = {
                                    if (!listenerEnabled) {
                                        openListenerSettings()
                                    } else if (!isRunning) {
                                        // 已授权未运行（重启后系统没绑上）：主动请系统重绑，
                                        // 不再只弹提示干等。
                                        requestSpeakRebindManual()
                                        ToastUtils.show(
                                            Res.string.speak_status_starting.getSync(),
                                        )
                                    } else if (
                                        toggleSpeakMaster() ==
                                            PlatformResult.Unsupported
                                    ) {
                                        ToastUtils.show(
                                            Res.string.platform_action_unsupported.getSync(),
                                        )
                                    }
                                },
                                callDndSnapshot = callDndSnapshot,
                                onOpenCallDnd = {
                                    mainVm.navigator.navigate(CallDndRoute)
                                },
                                carrierQuietSnapshot = carrierQuietSnapshot,
                                onOpenCarrierQuiet = {
                                    mainVm.navigator.navigate(
                                        CarrierQuietRoute,
                                    )
                                },
                                islandEnabled = islandEnabled,
                                islandOverlayGranted = islandOverlayGranted(),
                                onOpenIsland = {
                                    mainVm.navigator.navigate(IslandRoute)
                                },
                            )
                        }
                        Spacer(Modifier.height(gapBottom))
                        var showKeepAlive by remember { mutableStateOf(false) }
                        if (showKeepAlive) {
                            KeepAliveGuideDialog(onDismiss = { showKeepAlive = false })
                        }
                        Card(
                            modifier =
                                Modifier.fillMaxWidth().clickable { showKeepAlive = true },
                            shape = RoundedCornerShape(24.dp),
                            colors = homeCardColors,
                            border = homeCardBorder,
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(Res.string.keepalive_guide_title),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text =
                                            stringResource(
                                                Res.string.keepalive_guide_subtitle,
                                            ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = "›",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 20.sp,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        // 两个小胶囊 + 工作模式小字，左对齐。
                        HomeEntrance(index = 2, play = playEntrance) {
                            Column {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
                                    HomePill(
                                        text =
                                            if (remainingPermissions == 0) {
                                                "✓ " +
                                                    stringResource(
                                                        Res.string.home_permissions_ready
                                                    )
                                            } else {
                                                stringResource(
                                                    Res.string.home_permissions_not_ready
                                                )
                                            },
                                        warning = remainingPermissions > 0,
                                        onClick = {
                                            mainVm.navigator.navigate(PermissionSetupRoute)
                                        },
                                    )
                                    HomePill(
                                        text =
                                            stringResource(Res.string.work_mode_title) +
                                                " · " +
                                                stringResource(
                                                    if (
                                                        automatorMode ==
                                                            AutomatorMode.Automation
                                                    )
                                                        Res.string.home_work_mode_automation
                                                    else Res.string.home_work_mode_a11y_short
                                                ) +
                                                " ›",
                                        warning = false,
                                        onClick = {
                                            mainVm.navigator.navigate(WorkModeRoute)
                                        },
                                    )
                                }
                                if (showWorkHint) {
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text =
                                            stringResource(Res.string.home_work_mode_a11y_hint),
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 4.dp),
                                    )
                                }
                            }
                        }
                        // 最后一行距底部导航至少 12dp，滚动时同样保留。
                        Spacer(Modifier.height(12.dp))
                    }
                }
              }
            }
            // 不做下拉刷新：订阅更新走跳广告页订阅卡的立即更新；
            // onRefresh 只留给首页订阅失败状态的点按重试。
            content()
        }
    }
}

/**
 * 首页主卡：应用图标居中放大，下面状态/订阅两行居中，分隔线下面
 * 左右两半各自居中：今日跳过、帮你省下约多少时间。
 * 省时按今日跳过次数 × 3 秒估算，
 * 软件里没有现成的省时数据（heroSub 是订阅数据，不是省时）。
 */
@Composable
private fun HomeMainCard(
    status: String,
    serviceEnabled: Boolean,
    warning: Boolean,
    animationsEnabled: Boolean,
    subscriptionLine: String?,
    subscriptionFailed: Boolean = false,
    onSubscriptionClick: (() -> Unit)? = null,
    todayCount: Loadable<Int>,
    onOpenActionLog: () -> Unit,
) {
    val countValue = (todayCount as? Loadable.Ready)?.value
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
    val savedSeconds = animatedCount * 3
    val savedText =
        when {
            countValue == null -> "—"
            savedSeconds < 60 ->
                stringResource(Res.string.today_saved_seconds, savedSeconds.toString())
            savedSeconds < 3600 ->
                stringResource(Res.string.today_saved_minutes, (savedSeconds / 60).toString())
            else ->
                stringResource(Res.string.today_saved_hours, (savedSeconds / 3600).toString())
        }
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
    val lineHeightStyle =
        LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
        )
    // 圆圈整块合并成一个无障碍节点：读一遍今日跳过次数和点按去向，
    // 里面的三行文字不再逐行读。
    val circleDescription =
        if (countValue == null) {
            stringResource(Res.string.home_circle_description_no_count)
        } else {
            stringResource(Res.string.home_circle_description, countValue.toString())
        }
    val circleClickLabel = stringResource(Res.string.home_circle_open_log)
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 设计图比例：外圆约占内容宽 52%，内圆约外圆 82%，矮屏按高度收。
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val outer = minOf(maxWidth * 0.52f, 196.dp)
            Box(
                modifier =
                    Modifier.size(outer)
                        .clip(CircleShape)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.75f),
                                    MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.45f),
                                )
                            )
                        )
                        .border(1.dp, glassDividerColor, CircleShape)
                        .semantics(mergeDescendants = true) {
                            contentDescription = circleDescription
                        }
                        .clickable(onClickLabel = circleClickLabel, onClick = onOpenActionLog),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier.size(outer * 0.82f)
                            .clip(CircleShape)
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.92f),
                                        MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f),
                                    )
                                )
                            )
                            .border(1.dp, glassDividerColor, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(Res.string.home_today_skipped),
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (countValue == null) "—" else animatedCount.toString(),
                            fontFamily = FontFamily.Serif,
                            fontSize = 54.sp,
                            lineHeight = 58.sp,
                            maxLines = 1,
                            softWrap = false,
                            // 5 位数时自动缩小塞进内圆，不顶满不裁切。
                            autoSize =
                                TextAutoSize.StepBased(
                                    minFontSize = 30.sp,
                                    maxFontSize = 54.sp,
                                ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 10.dp),
                        )
                        Text(
                            text = stringResource(Res.string.home_today_skipped_unit),
                            fontSize = 14.sp,
                            lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(Res.string.today_saved_label) + " " + savedText,
            fontSize = 16.sp,
            lineHeight = 21.sp,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier =
                    Modifier.size(8.dp)
                        .alpha(if (breathing) dotAlpha else 1f)
                        .clip(CircleShape)
                        .background(
                            if (warning) MaterialTheme.colorScheme.error
                            else if (serviceEnabled) Color(0xFF2E9E63)
                            else MaterialTheme.colorScheme.outline
                        ),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text =
                    listOfNotNull(status, subscriptionLine)
                        .joinToString(" · "),
                fontSize = 14.sp,
                lineHeight = 19.sp,
                // 窄屏宁可折两行，也不缩到 11sp 看不清。
                maxLines = 2,
                autoSize =
                    TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 14.sp),
                color =
                    if (warning || subscriptionFailed) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier =
                    if (onSubscriptionClick != null) {
                        Modifier.clickable(onClick = onSubscriptionClick)
                    } else {
                        Modifier
                    },
            )
        }
    }
}

/** 功能列表：一张玻璃卡里五行，跳广告、通知朗读、来电免打扰、运营商静默、Dust 岛一行一个。 */
@Composable
private fun HomeFeatureList(
    rowMinHeight: Dp,
    animationsEnabled: Boolean,
    skipStatus: Pair<String, Color?>,
    skipChecked: Boolean,
    onSkipChange: (Boolean) -> Unit,
    voiceStatus: Pair<String, Color?>,
    voiceChecked: Boolean,
    onVoiceChange: () -> Unit,
    callDndSnapshot: CallDndUiSnapshot,
    onOpenCallDnd: () -> Unit,
    carrierQuietSnapshot: CarrierQuietUiSnapshot,
    onOpenCarrierQuiet: () -> Unit,
    islandEnabled: Boolean,
    islandOverlayGranted: Boolean,
    onOpenIsland: () -> Unit,
) {
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
    ) {
        Column {
            HomeFeatureRow(
                rowMinHeight = rowMinHeight,
                animationsEnabled = animationsEnabled,
                imageVector = GkIcons.SkipNext,
                title = stringResource(Res.string.skip_ads_title),
                status = skipStatus.first,
                statusColor = skipStatus.second,
                onClick = { onSkipChange(!skipChecked) },
            ) {
                HomeRowSwitch(checked = skipChecked, onCheckedChange = onSkipChange)
            }
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .height(1.dp)
                    .background(glassDividerColor)
            )
            HomeFeatureRow(
                rowMinHeight = rowMinHeight,
                animationsEnabled = animationsEnabled,
                imageVector = GkIcons.VolumeUp,
                title = stringResource(Res.string.speak_title),
                status = voiceStatus.first,
                statusColor = voiceStatus.second,
                onClick = onVoiceChange,
            ) {
                HomeRowSwitch(
                    checked = voiceChecked,
                    onCheckedChange = { onVoiceChange() },
                )
            }
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .height(1.dp)
                    .background(glassDividerColor)
            )
            val callStatus: Pair<String, Color?> =
                when (callDndSnapshot.state) {
                    CallDndFeatureState.On -> {
                        val deadline = callDndSnapshot.autoOffAtMillis
                        if (deadline == null) {
                            stringResource(Res.string.home_call_dnd_status_on) to
                                MaterialTheme.colorScheme.primary
                        } else {
                            stringResource(
                                Res.string.home_call_dnd_status_on_auto,
                                formatAutoOffClock(deadline),
                            ) to MaterialTheme.colorScheme.primary
                        }
                    }
                    CallDndFeatureState.PendingRestore ->
                        stringResource(Res.string.home_call_dnd_status_pending) to
                            MaterialTheme.colorScheme.error
                    else -> stringResource(Res.string.home_call_dnd_status_off) to null
                }
            HomeFeatureRow(
                rowMinHeight = rowMinHeight,
                animationsEnabled = animationsEnabled,
                imageVector = GkIcons.PhoneDisabled,
                title = stringResource(Res.string.call_dnd_title),
                status = callStatus.first,
                statusColor = callStatus.second,
                statusMaxLines = 3,
                onClick = onOpenCallDnd,
            ) {
                GkIcon(
                    imageVector = GkIcons.KeyboardArrowRight,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    contentDescription = null,
                )
            }
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .height(1.dp)
                    .background(glassDividerColor)
            )
            val carrierStatus: Pair<String, Color?> =
                when {
                    !carrierQuietSnapshot.supported ->
                        stringResource(
                            Res.string.home_carrier_quiet_status_unsupported,
                        ) to null
                    !carrierQuietSnapshot.anyInstalled ->
                        stringResource(
                            Res.string.carrier_quiet_no_component,
                        ) to null
                    carrierQuietSnapshot.enabled &&
                        carrierQuietSnapshot.allSilenced ->
                        stringResource(
                            Res.string.home_carrier_quiet_status_silenced,
                        ) to MaterialTheme.colorScheme.primary
                    carrierQuietSnapshot.restoreIncomplete ->
                        stringResource(
                            Res.string
                                .carrier_quiet_restore_incomplete_subtitle,
                        ) to MaterialTheme.colorScheme.error
                    carrierQuietSnapshot.attention ->
                        stringResource(
                            Res.string.home_carrier_quiet_status_attention,
                        ) to MaterialTheme.colorScheme.error
                    carrierQuietSnapshot.enabled ->
                        stringResource(
                            Res.string.home_carrier_quiet_status_on,
                        ) to null
                    else ->
                        stringResource(
                            Res.string.home_carrier_quiet_status_off,
                        ) to null
                }
            HomeFeatureRow(
                rowMinHeight = rowMinHeight,
                animationsEnabled = animationsEnabled,
                imageVector = GkIcons.NetworkNode,
                title = stringResource(Res.string.carrier_quiet_title),
                status = carrierStatus.first,
                statusColor = carrierStatus.second,
                statusMaxLines = 3,
                onClick = onOpenCarrierQuiet,
            ) {
                GkIcon(
                    imageVector = GkIcons.KeyboardArrowRight,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    contentDescription = null,
                )
            }
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .height(1.dp)
                    .background(glassDividerColor)
            )
            val islandStatus: Pair<String, Color?> =
                when {
                    islandEnabled && !islandOverlayGranted ->
                        stringResource(Res.string.island_need_overlay) to
                            MaterialTheme.colorScheme.error
                    islandEnabled ->
                        stringResource(Res.string.home_island_status_on) to
                            MaterialTheme.colorScheme.primary
                    else ->
                        stringResource(Res.string.home_island_status_off) to null
                }
            HomeFeatureRow(
                rowMinHeight = rowMinHeight,
                animationsEnabled = animationsEnabled,
                imageVector = GkIcons.Notifications,
                title = stringResource(Res.string.island_title),
                status = islandStatus.first,
                statusColor = islandStatus.second,
                statusMaxLines = 2,
                onClick = onOpenIsland,
            ) {
                GkIcon(
                    imageVector = GkIcons.KeyboardArrowRight,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    contentDescription = null,
                )
            }
        }
    }
}

/** 功能行：图标方块、标题状态、右边控件；行高只设最小值，字体放大自己撑高。 */
@Composable
private fun HomeFeatureRow(
    rowMinHeight: Dp,
    animationsEnabled: Boolean,
    imageVector: ImageVector,
    title: String,
    status: String,
    statusColor: Color?,
    statusMaxLines: Int = 1,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .heightIn(min = rowMinHeight)
                .background(
                    if (animationsEnabled && pressed) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                    } else {
                        Color.Transparent
                    }
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                )
                .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                fontSize = 17.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                autoSize =
                    TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 17.sp),
                color = MaterialTheme.colorScheme.onSurface,
            )
            // 开关切换时状态文字淡入淡出，系统关闭动画时直接换。
            if (animationsEnabled) {
                Crossfade(targetState = status to statusColor, label = "rowStatus") { state ->
                    Text(
                        text = state.first,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        maxLines = statusMaxLines,
                        overflow = TextOverflow.Ellipsis,
                        color = state.second ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    text = status,
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    maxLines = statusMaxLines,
                    overflow = TextOverflow.Ellipsis,
                    color = statusColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        trailing()
    }
}

/** 功能行开关占 54×32dp：Material 开关本体 52×32dp，缩放贴合设计尺寸。 */
@Composable
private fun HomeRowSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Box(Modifier.size(width = 54.dp, height = 32.dp), contentAlignment = Alignment.Center) {
        GkSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier =
                Modifier.graphicsLayer {
                    scaleX = 54f / 52f
                    scaleY = 1f
                },
        )
    }
}

/** 首页小胶囊：权限状态、工作模式，玻璃底 1dp 描边。 */
@Composable
private fun HomePill(text: String, warning: Boolean, onClick: () -> Unit) {
    // 触控区高 48dp，胶囊视觉仍是 40dp。
    Box(
        modifier =
            Modifier.height(48.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier.height(40.dp)
                    .glassSurface(RoundedCornerShape(999.dp))
                    .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                fontSize = 14.sp,
                lineHeight = 17.sp,
                maxLines = 1,
                softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 14.sp),
                color =
                    if (warning) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** 自动关闭时刻：今天只写时分，跨天带日期，和来电页口径一致。 */
private fun formatAutoOffClock(millis: Long): String {
    val zone = ZoneId.systemDefault()
    val dateTime = Instant.ofEpochMilli(millis).atZone(zone)
    val pattern =
        if (dateTime.toLocalDate() == LocalDate.now(zone)) "HH:mm" else "MM-dd HH:mm"
    return dateTime.format(DateTimeFormatter.ofPattern(pattern))
}

/** 订阅更新状态那段：沿用原来首页那行的数据和判断，没开订阅或快照缺失时不显示。 */
@Composable
private fun subsUpdatePart(
    heroSubItem: li.gkd.db.SubsItem?,
    heroSubRaw: li.gkd.app.subscription.RawSubscription?,
    updateState: SubscriptionRepository.UpdateState,
    lastSuccessAt: Long,
    persistedSuccessAt: Long,
): String? {
    // 快照缺失时不显示裸 id：667 有固定名可以显示，其余订阅等快照回来再显示。
    if (heroSubItem == null || (heroSubItem.id != 667L && heroSubRaw == null)) {
        return null
    }
    // 首页状态行短写法：订阅 667 · 16:25 已检查（拿到新版写更新），保证一行放下。
    val shortName =
        stringResource(Res.string.home_subs_short_name, heroSubItem.id.toString())
    return when (updateState.status) {
        SubscriptionRepository.UpdateStatus.Updating ->
            stringResource(Res.string.home_subs_updating, shortName)
        SubscriptionRepository.UpdateStatus.Failure ->
            stringResource(Res.string.home_subs_failed, shortName)
        else -> {
            // Memory first, then the persisted last-success time
            // (reopening the app still shows the last successful
            // check), then the subscription's mtime.
            val atMillis =
                li.gkd.app.subscription.subscriptionDisplayMillis(
                    lastSuccessAt,
                    persistedSuccessAt,
                    heroSubItem.mtime,
                )
            val zone = ZoneId.systemDefault()
            val dateTime = Instant.ofEpochMilli(atMillis).atZone(zone)
            val timeText =
                if (dateTime.toLocalDate() == LocalDate.now(zone)) {
                    dateTime.format(DateTimeFormatter.ofPattern("HH:mm"))
                } else {
                    dateTime.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                }
            stringResource(
                if (
                    li.gkd.app.subscription.subscriptionHomeTimeIsUpdateTime(
                        updateState,
                        lastSuccessAt,
                        persistedSuccessAt,
                    )
                ) {
                    Res.string.home_subs_updated_at
                } else {
                    Res.string.home_subs_checked_at
                },
                shortName,
                timeText,
            )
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
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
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
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GkIcon(
            imageVector = imageVector,
            modifier =
                Modifier.clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(6.dp)
                    .size(22.dp),
            tint = MaterialTheme.colorScheme.primary,
            contentDescription = null,
        )
        Spacer(modifier = Modifier.width(itemHorizontalPadding))
        content()
    }
}
