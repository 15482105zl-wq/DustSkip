package li.gkd.app.ui.home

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
import androidx.compose.foundation.BorderStroke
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
import li.gkd.app.ui.navigation.SkipAdsRoute
import li.gkd.app.ui.navigation.SpeakRoute
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.navigation.WorkModeRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.animationsEnabled
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.ui.platform.islandOverlayGranted
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeIslandA11yOverlay
import li.gkd.app.ui.platform.observeIslandA11yRunning
import com.dustan.skipread.island.IslandLogic
import li.gkd.app.ui.platform.observeIslandEnabled
import li.gkd.app.ui.platform.observeIslandWindowStatus
import li.gkd.app.ui.platform.observeSpeakRunning
import li.gkd.app.ui.platform.observeSpeakSelectedCount
import li.gkd.app.ui.platform.observeSpeakMasterEnabled
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndHomeBannerClick
import li.gkd.app.ui.settings.CallDndHomeBannerKind
import li.gkd.app.ui.settings.CallDndImsRestoreOutcome
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.ui.settings.CallDndUiSnapshot
import li.gkd.app.ui.settings.CarrierQuietUiSnapshot
import li.gkd.app.ui.settings.callDndCheckExpiredOnOpen
import li.gkd.app.ui.settings.callDndHomeBannerClick
import li.gkd.app.ui.settings.callDndHomeBannerKind
import li.gkd.app.ui.settings.callDndOpenNotificationSettings
import li.gkd.app.ui.settings.callDndSlotLabel
import li.gkd.app.ui.settings.callDndStateFlow
import li.gkd.app.ui.settings.carrierQuietCheck
import li.gkd.app.ui.settings.carrierQuietStateFlow
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.subscription.HomeSkipAdsStatus
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.app.subscription.EnabledRuleScope
import li.gkd.app.subscription.enabledSubscriptionHasRules
import li.gkd.app.subscription.enabledSubscriptionRuleScope
import li.gkd.app.subscription.homeSkipAdsStatus
import li.gkd.app.ui.subscription.SubsManageUiState
import li.gkd.app.util.ToastUtils
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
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
    val speakSelectedCount by
        observeSpeakSelectedCount().collectAsStateWithLifecycle()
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
    // 主无障碍服务只在工作模式选了“无障碍”时才要求：选了“自动化”时点击滑动走特权服务，
    // 系统还会自动关闭主无障碍服务（“当前应用使用自动化，无障碍将自动关闭”），
    // 所以自动化下无障碍那行不显示、也不计入未完成数。
    // 注意 a11yEnabled 只认主服务（标准/特权两个组件），自动化下的“伴生无障碍”
    // （SelectToSpeakServiceCompanion）是另一个服务，不算在这里。
    val automatorMode = AutomatorMode.entries.findOption(store.automatorMode)
    // 首页订阅行只显示开着的订阅；多个开着时优先取 667；
    // 一个都没开着时不显示订阅行。
    val enabledSubItems = subscriptionsState.value?.subItems?.filter { it.enable }.orEmpty()
    // 跳广告真状态一份判定，计数与功能行共用：订阅未加载完/
    // 加载失败/无启用订阅都不算已开启，不拿 null 恒真假报。
    val skipAdsStatus = homeSkipAdsStatus(
        serviceEnabled = platform.serviceEnabled,
        enableMatch = store.enableMatch,
        subscriptionsState = subscriptionsState,
        hasEnabledSubscription = enabledSubItems.isNotEmpty(),
        hasEnabledRules = enabledSubscriptionHasRules(
            enabledSubItems.map { it.id },
            subscriptionsState.value?.subscriptions.orEmpty(),
            subscriptionsState.value?.configSnapshot,
        ),
    )
    val skipRuleScope = enabledSubscriptionRuleScope(
        enabledSubItems.map { it.id },
        subscriptionsState.value?.subscriptions.orEmpty(),
        subscriptionsState.value?.configSnapshot,
    )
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
        // Keep the call-DND banner honest while home is open:
        // Shizuku stopping, notification permission changing, a
        // SIM moving slot, or the auto-off deadline passing must
        // not leave stale banner state on screen.
        LaunchedEffect(Unit) {
            while (true) {
                callDndCheckExpiredOnOpen()
                delay(15_000)
            }
        }
        val carrierQuietSnapshot by carrierQuietStateFlow()
            .collectAsStateWithLifecycle()
        val islandEnabled by observeIslandEnabled()
            .collectAsStateWithLifecycle()
        val islandA11yOverlay by observeIslandA11yOverlay()
            .collectAsStateWithLifecycle()
        val islandA11yRunning by observeIslandA11yRunning()
            .collectAsStateWithLifecycle()
        // 岛窗口可用口径与岛页一致：普通悬浮窗授权，或无障碍层
        // 开关开且无障碍在跑。计数与副标题共用这一份，
        // 无障碍层能显示时不再报还差悬浮窗。
        val islandWindowStatus by observeIslandWindowStatus()
            .collectAsStateWithLifecycle()
        // 窗口真状态叠加：建窗失败（无障碍层失败且没普通
        // 权限，或普通窗 addView 失败）一票否决，不按权限
        // 推测假报可用；UNKNOWN 是还没建过窗/失败已清待
        // 重新判定，有权限就算可用，下次建窗失败会置失败态。
        val islandWindowGranted = IslandLogic.windowUsable(
            overlayGranted = islandOverlayGranted(),
            a11yOverlay = islandA11yOverlay,
            a11yRunning = islandA11yRunning,
            status = islandWindowStatus,
        )
        val islandWindowFallback =
            islandWindowStatus ==
                IslandLogic.WindowStatus.FALLBACK_ORDINARY
        val animationsEnabled = remember(host) { host.animationsEnabled() }
        val playEntrance =
            remember { animationsEnabled && !HomeEntranceState.played }
        LaunchedEffect(Unit) { HomeEntranceState.played = true }
        // 首页运营商静默状态实际回读：本进程还没查过时读
        // 一次（应用重启或手机重启后重新查）；查过就正常
        // 显示上次结果，不再每 15 秒复查闪动。手动检查和
        // 每次操作仍真回读，Shizuku 没就绪时检查会把旧
        // 状态清成未检查。
        LaunchedEffect(Unit) {
            while (true) {
                val quiet = carrierQuietStateFlow().value
                if (!quiet.hasCheckResult &&
                    quiet.supported && quiet.anyInstalled &&
                    (quiet.enabled || quiet.restoreIncomplete ||
                        quiet.targets.any { it.restoreIncomplete } ||
                        quiet.custom.any {
                            it.enabled || it.restoreIncomplete
                        })
                ) {
                    runCatching { carrierQuietCheck() }
                }
                kotlinx.coroutines.delay(15_000)
            }
        }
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
            // An accepted but unconfirmed restore (Off +
            // Unverified) also banners: the home row must
            // not hide that calls are not confirmed back.
            // One banner decision for text, colour and click:
            // they used to branch separately and disagreed
            // (a confirmed On banner saying "not restored
            // yet", a "see details" text opening notification
            // settings). Off with a mask-original-unknown
            // outcome still owes a restore and banners too.
            val bannerKind = callDndHomeBannerKind(
                state = callDndSnapshot.state,
                imsVerifiedOff = callDndSnapshot.imsVerifiedOff,
                restoreOutcome = callDndSnapshot.restoreOutcome,
                shizukuReady = callDndSnapshot.shizukuReady,
                notificationsGranted =
                    callDndSnapshot.notificationsGranted,
            )
            val showBanner = bannerKind != null
            // 条件块（来电提示条、权限卡、警告卡）排在圆圈下面、功能列表上面，
            // 圆圈位置和比例不被提醒挤动；全完成时一块都不显示。
            // 高度估算含各自下面的 10dp 间距，放不下整页滚动。
            val optionalHeight = if (showBanner) 84.dp + 10.dp else 0.dp
            // 主卡高估算（圆圈 + 省时行 + 状态行）：宁可多算，
            // 估算只影响空隙分配，实际放不下会滚动，不裁内容。
            val mainCardHeight = 228.dp + 30.dp * fontScale
            val rowMinHeight = 64.dp
            var gapTop = 10.dp
            var gapMiddle = 14.dp
            var gapBottom = 14.dp
            fun totalHeight(): Dp =
                optionalHeight +
                    gapTop +
                    mainCardHeight +
                    gapMiddle +
                    (rowMinHeight * 5 + 4.dp) +
                    gapBottom +
                    76.dp +
                    12.dp
            fun fits() = totalHeight() <= availHeight - 16.dp
            // a. 三份空隙一点点缩到 10dp。
            while (!fits() && (gapTop > 10.dp || gapMiddle > 10.dp || gapBottom > 10.dp)) {
                if (gapTop > 10.dp) gapTop = maxOf(10.dp, gapTop - 1.dp)
                if (gapMiddle > 10.dp) gapMiddle = maxOf(10.dp, gapMiddle - 1.dp)
                if (gapBottom > 10.dp) gapBottom = maxOf(10.dp, gapBottom - 1.dp)
            }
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
                                enabledFeatureCount =
                                    listOf(
                                        skipAdsStatus ==
                                            HomeSkipAdsStatus.Enabled,
                                        isRunning && masterEnabled &&
                                            speakSelectedCount > 0,
                                        islandEnabled && islandWindowGranted &&
                                            listenerEnabled,
                                        callDndSnapshot.state ==
                                            CallDndFeatureState.On,
                                        (carrierQuietSnapshot.enabled &&
                                            carrierQuietSnapshot
                                                .wantedCount > 0) ||
                                            carrierQuietSnapshot.custom.any {
                                                it.enabled
                                            },
                                    ).count { it },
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
                            // Solid, bold, bordered: this banner is
                            // the warning that calls may be
                            // restricted (or not fully blocked)
                            // and that a restore is still owed. A
                            // pale tint was too easy to miss.
                            val kind = bannerKind
                                ?: CallDndHomeBannerKind.On
                            val bannerBlocked =
                                kind != CallDndHomeBannerKind.On
                            Card(
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .clickable {
                                            if (callDndHomeBannerClick(
                                                    kind,
                                                ) ==
                                                CallDndHomeBannerClick
                                                    .NotificationSettings
                                            ) {
                                                // Straight to the fix:
                                                // notification settings,
                                                // not just the feature
                                                // page saying it is off.
                                                val result =
                                                    callDndOpenNotificationSettings()
                                                if (result !is
                                                    PlatformResult.Success ||
                                                    !result.value
                                                ) {
                                                    mainVm.navigator
                                                        .navigate(
                                                            CallDndRoute,
                                                        )
                                                }
                                            } else {
                                                mainVm.navigator.navigate(
                                                    CallDndRoute,
                                                )
                                            }
                                        },
                                shape = MaterialTheme.shapes.large,
                                colors =
                                    CardDefaults.cardColors(
                                        containerColor =
                                            if (bannerBlocked) {
                                                MaterialTheme.colorScheme
                                                    .error
                                            } else {
                                                MaterialTheme.colorScheme
                                                    .primary
                                            },
                                        contentColor =
                                            if (bannerBlocked) {
                                                MaterialTheme.colorScheme
                                                    .onError
                                            } else {
                                                MaterialTheme.colorScheme
                                                    .onPrimary
                                            },
                                    ),
                                border = BorderStroke(
                                    2.dp,
                                    MaterialTheme.colorScheme.onSurface
                                        .copy(alpha = 0.35f),
                                ),
                            ) {
                                Text(
                                    text = when (kind) {
                                        CallDndHomeBannerKind
                                            .MaskOriginalUnknown ->
                                            stringResource(
                                                Res.string.call_dnd_home_banner_mask_unknown,
                                                callDndSlotLabel(
                                                    callDndSnapshot
                                                        .maskUnknownSlots
                                                        .ifEmpty {
                                                            callDndSnapshot
                                                                .activeSlots
                                                        },
                                                ),
                                            )
                                        CallDndHomeBannerKind
                                            .OnStillRegistered ->
                                            stringResource(
                                                Res.string
                                                    .call_dnd_home_banner_on_still_registered,
                                                callDndSimLabel(callDndSnapshot),
                                            )
                                        CallDndHomeBannerKind
                                            .PendingBlockedShizuku ->
                                            stringResource(
                                                Res.string
                                                    .call_dnd_home_banner_blocked_shizuku,
                                            )
                                        CallDndHomeBannerKind
                                            .PendingBlockedNotification ->
                                            stringResource(
                                                Res.string
                                                    .call_dnd_home_banner_blocked_notification,
                                            )
                                        CallDndHomeBannerKind
                                            .Pending ->
                                            stringResource(
                                                Res.string.call_dnd_home_banner_pending,
                                                callDndSimLabel(callDndSnapshot),
                                            )
                                        CallDndHomeBannerKind.On ->
                                            stringResource(
                                                Res.string.call_dnd_home_banner_on,
                                            )
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(
                                        horizontal = 16.dp, vertical = 14.dp,
                                    ),
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        // 功能列表：五个功能一行一个，点行进各自独立页。
                        // 权限警告不在首页串门：跳广告的在跳广告页、朗读的在朗读页。
                        HomeEntrance(index = 1, play = playEntrance) {
                            HomeFeatureList(
                                rowMinHeight = rowMinHeight,
                                animationsEnabled = animationsEnabled,
                                skipStatus =
                                    when (skipAdsStatus) {
                                        // 规则匹配关着时跳广告实际不工作，状态行必须说清，
                                        // 不能只显示已开启。
                                        HomeSkipAdsStatus.Paused ->
                                            stringResource(Res.string.rule_matching_paused) to
                                                MaterialTheme.colorScheme.error
                                        // 订阅加载失败明说，不假报已开启。
                                        HomeSkipAdsStatus.LoadFailed ->
                                            stringResource(
                                                Res.string.subscription_load_failed,
                                            ) to MaterialTheme.colorScheme.error
                                        HomeSkipAdsStatus.Loading ->
                                            stringResource(Res.string.subs_loading) to
                                                MaterialTheme.colorScheme.error
                                        // 没启用任何订阅时没有规则在跳，
                                        // 首页不假报已开启。
                                        HomeSkipAdsStatus.NoneEnabled ->
                                            stringResource(Res.string.subs_none_enabled) to
                                                MaterialTheme.colorScheme.error
                                        // 订阅开着但没规则在跳，如实说，不假报已开启。
                                        HomeSkipAdsStatus.NoRules ->
                                            stringResource(Res.string.subs_no_rules) to
                                                MaterialTheme.colorScheme.error
                                        HomeSkipAdsStatus.Enabled ->
                                            stringResource(
                                                when {
                                                    skipRuleScope ==
                                                        EnabledRuleScope
                                                            .GlobalOnly ->
                                                        Res.string
                                                            .skip_ads_global_only
                                                    // 按实际在跑的服务写，
                                                    // 不按设置里的模式猜。
                                                    platform
                                                        .automationRunning ->
                                                        Res.string
                                                            .skip_ads_automation_enabled
                                                    platform.a11yRunning ->
                                                        Res.string
                                                            .skip_ads_enabled
                                                    automatorMode ==
                                                        AutomatorMode
                                                            .Automation ->
                                                        Res.string
                                                            .skip_ads_automation_enabled
                                                    else -> Res.string
                                                        .skip_ads_enabled
                                                }
                                            ) to null
                                        HomeSkipAdsStatus.Disabled ->
                                            if (serviceWarning) {
                                                serviceSubtitle to
                                                    MaterialTheme.colorScheme.error
                                            } else {
                                                stringResource(
                                                    Res.string.skip_ads_disabled,
                                                ) to null
                                            }
                                    },
                                onOpenSkipAds = {
                                    mainVm.navigator.navigate(SkipAdsRoute)
                                },
                                voiceStatus =
                                    when {
                                        !listenerEnabled ->
                                            stringResource(Res.string.home_status_unauthorized) to
                                                MaterialTheme.colorScheme.error
                                        !masterEnabled && isRunning ->
                                            stringResource(Res.string.home_status_paused) to
                                                MaterialTheme.colorScheme.error
                                        isRunning &&
                                            speakSelectedCount == 0 ->
                                            stringResource(
                                                Res.string
                                                    .home_voice_status_no_apps,
                                            ) to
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
                                onOpenSpeak = {
                                    mainVm.navigator.navigate(SpeakRoute)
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
                                islandWindowGranted = islandWindowGranted,
                                islandWindowFallback = islandWindowFallback,
                                islandListenerEnabled = listenerEnabled,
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
                        // 保活引导留首页原位（boss 定）；权限/工作模式胶囊已挪跳广告页顶部。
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
    enabledFeatureCount: Int,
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
        // 首页圆圈与朗读页同大小同样式（共享组件）：圆内应用总状态，只显示不带开关。
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            GkStatusCircle(
                text = stringResource(
                    if (enabledFeatureCount > 0) Res.string.home_circle_running
                    else Res.string.home_circle_stopped,
                ),
                active = enabledFeatureCount > 0 && !warning,
                circleSize = unifiedCircleSize(maxWidth, 1000.dp),
                compact = false,
                description = circleDescription,
            )
        }
        Spacer(Modifier.height(8.dp))
        GkCircleHint(
            text = stringResource(
                Res.string.home_circle_hint,
                enabledFeatureCount.toString(),
            ),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(Res.string.home_today_skipped) + " " +
                (if (countValue == null) "—" else animatedCount.toString()) +
                stringResource(Res.string.home_today_skipped_unit) + " · " +
                stringResource(Res.string.today_saved_label) + " " + savedText,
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

/** 功能列表：一张玻璃卡里五行，跳广告、通知朗读、Dust 岛、来电免打扰、运营商静默，点行进各自独立页。 */
@Composable
private fun HomeFeatureList(
    rowMinHeight: Dp,
    animationsEnabled: Boolean,
    skipStatus: Pair<String, Color?>,
    onOpenSkipAds: () -> Unit,
    voiceStatus: Pair<String, Color?>,
    onOpenSpeak: () -> Unit,
    islandEnabled: Boolean,
    islandWindowGranted: Boolean,
    islandWindowFallback: Boolean = false,
    islandListenerEnabled: Boolean,
    onOpenIsland: () -> Unit,
    callDndSnapshot: CallDndUiSnapshot,
    onOpenCallDnd: () -> Unit,
    carrierQuietSnapshot: CarrierQuietUiSnapshot,
    onOpenCarrierQuiet: () -> Unit,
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
                statusMaxLines = 2,
                onClick = onOpenSkipAds,
            ) { HomeRowArrow() }
            HomeRowDivider()
            HomeFeatureRow(
                rowMinHeight = rowMinHeight,
                animationsEnabled = animationsEnabled,
                imageVector = GkIcons.VolumeUp,
                title = stringResource(Res.string.speak_title),
                status = voiceStatus.first,
                statusColor = voiceStatus.second,
                statusMaxLines = 2,
                onClick = onOpenSpeak,
            ) { HomeRowArrow() }
            HomeRowDivider()
            val islandStatus: Pair<String, Color?> =
                when {
                    islandEnabled && !islandWindowGranted ->
                        stringResource(Res.string.island_need_overlay) to
                            MaterialTheme.colorScheme.error
                    // 计数与这里同口径（开关+窗口可用，含无障碍层），
                    // 但没通知使用权时
                    // 副标题如实说还差通知使用权，不冒充已开启能弹。
                    islandEnabled && !islandListenerEnabled ->
                        stringResource(Res.string.island_need_listener) to
                            MaterialTheme.colorScheme.error
                    // 退普通层能显示但盖不住横幅，首页如实标注。
                    islandEnabled && islandWindowFallback ->
                        stringResource(Res.string.island_status_fallback) to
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
            ) { HomeRowArrow() }
            HomeRowDivider()
            val maskOriginalUnknown =
                callDndSnapshot.restoreOutcome ==
                    CallDndImsRestoreOutcome.MaskOriginalUnknown
            // Only an explicitly still-registered card is
            // red; an unreadable state displays as on.
            val stillRegistered =
                callDndSnapshot.imsVerifiedOff == false
            val callStatus: Pair<String, Color?> =
                when (callDndSnapshot.state) {
                    CallDndFeatureState.On -> {
                        val deadline = callDndSnapshot.autoOffAtMillis
                        if (!stillRegistered &&
                            !callDndSnapshot.shizukuReady
                        ) {
                            // On record, Shizuku not running: not
                            // re-verified, calls may ring through.
                            stringResource(
                                Res.string
                                    .home_call_dnd_status_on_shizuku_not_ready,
                            ) to MaterialTheme.colorScheme.error
                        } else
                        if (deadline == null) {
                            stringResource(
                                if (stillRegistered) {
                                    Res.string
                                        .home_call_dnd_status_on_still_registered
                                } else {
                                    Res.string.home_call_dnd_status_on
                                },
                            ) to
                                if (stillRegistered) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                        } else {
                            stringResource(
                                if (stillRegistered) {
                                    Res.string
                                        .home_call_dnd_status_on_auto_still_registered
                                } else {
                                    Res.string
                                        .home_call_dnd_status_on_auto
                                },
                                formatAutoOffClock(deadline),
                            ) to if (stillRegistered) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                        }
                    }
                    CallDndFeatureState.PendingRestore ->
                        stringResource(Res.string.home_call_dnd_status_pending) to
                            MaterialTheme.colorScheme.error
                    else -> if (maskOriginalUnknown) {
                        stringResource(
                            Res.string.home_call_dnd_status_pending,
                        ) to MaterialTheme.colorScheme.error
                    } else {
                        stringResource(
                            Res.string.home_call_dnd_status_off,
                        ) to null
                    }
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
            ) { HomeRowArrow() }
            HomeRowDivider()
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
                    carrierQuietSnapshot.displaySilenced ->
                        stringResource(
                            Res.string.home_carrier_quiet_status_silenced,
                        ) to MaterialTheme.colorScheme.primary
                    carrierQuietSnapshot.restoreIncomplete ->
                        stringResource(
                            Res.string
                                .carrier_quiet_restore_incomplete_subtitle,
                        ) to MaterialTheme.colorScheme.error
                    carrierQuietSnapshot.showPartial ||
                        carrierQuietSnapshot.failedItems
                            .isNotEmpty() ->
                        stringResource(
                            Res.string.home_carrier_quiet_status_attention,
                        ) to MaterialTheme.colorScheme.error
                    carrierQuietSnapshot.enabled &&
                        carrierQuietSnapshot.wantedCount == 0 &&
                        carrierQuietSnapshot.hasCheckResult ->
                        stringResource(
                            Res.string
                                .home_carrier_quiet_status_no_wanted,
                        ) to MaterialTheme.colorScheme.error
                    carrierQuietSnapshot.enabled ->
                        stringResource(
                            Res.string.home_carrier_quiet_status_on,
                        ) to MaterialTheme.colorScheme.error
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
            ) { HomeRowArrow() }
        }
    }
}

@Composable
private fun HomeRowDivider() {
    Box(
        Modifier.fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(1.dp)
            .background(glassDividerColor)
    )
}

@Composable
private fun HomeRowArrow() {
    GkIcon(
        imageVector = GkIcons.KeyboardArrowRight,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        contentDescription = null,
    )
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

/**
 * 跳广告页顶部：只显示跳广告自己的权限（无障碍/特权/电池）与工作模式，
 * 从首页挪来；朗读的通知使用权不在这里数、不用朗读的人不用开。
 * 服务开关在工作模式页，首页五行只负责进页。
 */
@Composable
fun SkipAdsPermissionHeader(vm: HomeViewModel) {
    val mainVm = MainViewModel.requireCurrent()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val platform = dashboardPlatformState()
    RefreshPermissions()
    val batteryUnrestricted = ignoresBatteryOptimizations()
    val automatorMode = AutomatorMode.entries.findOption(store.automatorMode)
    // 自动化模式数特权服务，不只数电池：特权没连时胶囊不能报已完成。
    // 无障碍数真绑定（a11yReady），与自动引导、引导页同一口径：
    // 名单勾着但服务没绑上时胶囊不能报已完成/剩余 0。
    val remainingPermissions = skipAdsPermissionRemaining(
        useA11y = automatorMode == AutomatorMode.A11y,
        a11yReady = platform.a11yReady,
        privilegeReady = platform.privilegeReady,
        batteryUnrestricted = batteryUnrestricted,
    )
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
    val connected = platform.privilegeStatus == DashboardPrivilegeStatus.Connected
    val warningTitle =
        when {
            connected && platform.privilegeCapabilities?.restricted == true ->
                Res.string.adb_permission_restricted
            !connected && platform.restricted -> Res.string.app_permission_restricted
            else -> null
        }
    var retainedWarningTitle by remember { mutableStateOf(warningTitle) }
    if (warningTitle != null) retainedWarningTitle = warningTitle
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 权限一行、工作模式一行，和其他页权限胶囊行同一样式。
        GkPermissionPillRow(
            title = stringResource(Res.string.skip_permission_title),
            status =
                if (remainingPermissions == 0) {
                    stringResource(Res.string.permission_done)
                } else {
                    stringResource(
                        Res.string.skip_permission_missing,
                        remainingPermissions.toString(),
                    )
                },
            granted = remainingPermissions == 0,
            onClick = { mainVm.navigator.navigate(PermissionSetupRoute) },
        )
        GkPermissionPillRow(
            title = stringResource(Res.string.work_mode_title),
            status =
                stringResource(
                    if (automatorMode == AutomatorMode.Automation)
                        Res.string.home_work_mode_automation
                    else Res.string.home_work_mode_a11y_short
                ) + " ›",
            granted = true,
            onClick = { mainVm.navigator.navigate(WorkModeRoute) },
        )
        if (automatorMode == AutomatorMode.A11y) {
            Text(
                text = stringResource(Res.string.home_work_mode_a11y_hint),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        if (remainingPermissions > 0) {
            PermissionGuideCard(
                remainingPermissions = remainingPermissions,
                onClick = { mainVm.navigator.navigate(PermissionSetupRoute) },
            )
        }
        if (warningTitle != null) {
            DashboardWarningCard(
                title = stringResource(requireNotNull(retainedWarningTitle)),
                description =
                    stringResource(
                        if (retainedWarningTitle == Res.string.adb_permission_restricted)
                            Res.string.adb_restricted_privilege_notice
                        else Res.string.permission_restricted_privilege_notice,
                    ),
                onClickLabel = stringResource(Res.string.restriction_details_open),
                onClick = { vm.setShowRestrictionDetails(true) },
            )
        }
    }
}
