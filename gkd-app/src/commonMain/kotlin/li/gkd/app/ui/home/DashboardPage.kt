package li.gkd.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPermissionRestrictionDialog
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

/**
 * 首页大圆圈：今日跳过数字居中，深色底、细边框，外圈绿色弧线只作装饰，
 * 不表示任何目标进度。点圆圈进动作记录，和原来点“今日跳过”去的是同一页。
 */
@Composable
private fun TodayCircle(
    circleSize: Dp,
    todayCount: Loadable<Int>,
    onOpenActionLog: () -> Unit,
) {
    val countValue = (todayCount as? Loadable.Ready)?.value
    val countText = countValue?.toString() ?: "—"
    val actionLogLabel = stringResource(Res.string.action_log_open)
    val arcColor = MaterialTheme.colorScheme.primary
    Box(
        modifier =
            Modifier.size(circleSize)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.inverseSurface)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                .semantics(mergeDescendants = true) {
                    this.onClick(label = actionLogLabel, action = null)
                }
                .clickable(onClick = onOpenActionLog),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(7.dp)) {
            drawArc(
                color = arcColor,
                startAngle = 126f,
                sweepAngle = 288f,
                useCenter = false,
                style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 24.dp),
        ) {
            Text(
                text = stringResource(Res.string.home_today_skipped_label),
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
            )
            Text(
                text = countText,
                fontSize =
                    when {
                        countText.length > 3 -> 52.sp
                        circleSize >= 170.dp -> 68.sp
                        circleSize >= 150.dp -> 58.sp
                        circleSize >= 130.dp -> 50.sp
                        else -> 42.sp
                    },
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(Res.string.home_today_skipped_unit),
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 状态小胶囊：沿用原来的状态判断和颜色，只是文字放进胶囊。 */
@Composable
private fun StatusCapsule(status: String, serviceEnabled: Boolean, warning: Boolean) {
    val dotColor =
        when {
            warning -> MaterialTheme.colorScheme.error
            serviceEnabled -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.outline
        }
    Row(
        modifier =
            Modifier.clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(50),
                )
                .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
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
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // 首页固定一屏，不上下滑：可用高度扣掉顶栏和底栏后，
            // 先给固定内容留位，剩下的给大圆圈（上限 200dp），
            // 多余空间由权重间隔分配，信息条贴近底部，不留空。
            // 权限卡、提示条、警告卡出现时圆圈和方块进一步缩小，保证放得下。
            val availHeight =
                maxHeight - padding.calculateTopPadding() - padding.calculateBottomPadding()
            val showBanner =
                callDndSnapshot.state == CallDndFeatureState.On ||
                    callDndSnapshot.state == CallDndFeatureState.PendingRestore
            val optionalHeight =
                (if (showBanner) 68.dp else 0.dp) +
                    (if (remainingPermissions > 0) 88.dp else 0.dp) +
                    (if (warningTitle != null) 104.dp else 0.dp)
            val compact = availHeight < 620.dp || optionalHeight > 0.dp
            val sectionGap = if (compact) 6.dp else 8.dp
            val squareHeight =
                when {
                    availHeight >= 640.dp -> 168.dp
                    availHeight >= 580.dp -> 156.dp
                    else -> 144.dp
                } - if (optionalHeight > 0.dp) 12.dp else 0.dp
            // 固定内容估算：胶囊与省时行 76、方块、提示小字最多两行 36、
            // 信息条 56、工作模式小字 16、固定间隔与底部留白。
            val fixedHeight =
                76.dp + squareHeight + 36.dp + 56.dp + 16.dp + sectionGap * 5 + 12.dp
            val circleSize =
                (availHeight - fixedHeight - optionalHeight).coerceIn(104.dp, 200.dp)
            Column(
                Modifier.fillMaxSize()
                    .then(Modifier.glassBackdrop())
                    .padding(padding)
                    .padding(horizontal = itemHorizontalPadding)
                    .padding(bottom = 12.dp),
            ) {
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
                }
                if (showBanner && (remainingPermissions > 0 || warningTitle != null)) {
                    Spacer(Modifier.height(sectionGap))
                }
                // 权限没齐时权限卡继续放在标题下面、大圆圈上面，逻辑不变。
                if (remainingPermissions > 0) {
                    PermissionGuideCard(
                        remainingPermissions = remainingPermissions,
                        onClick = { mainVm.navigator.navigate(PermissionSetupRoute) },
                    )
                }
                if (remainingPermissions > 0 && warningTitle != null) {
                    Spacer(Modifier.height(sectionGap))
                }
                AnimatedVisibility(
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
                Spacer(Modifier.height(sectionGap))
                Spacer(Modifier.weight(1.2f))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TodayCircle(
                        circleSize = circleSize,
                        todayCount = todayCount,
                        onOpenActionLog = { mainVm.navigator.navigate(ActionLogRoute()) },
                    )
                    StatusCapsule(
                        status = serviceSubtitle,
                        serviceEnabled = platform.serviceEnabled,
                        warning = serviceWarning,
                    )
                    SavedAndSubsLine(
                        todayCount = todayCount,
                        heroSubItem = heroSubItem,
                        heroSubRaw = heroSubRaw,
                    )
                }
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.height(sectionGap))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // 跳广告：警告状态（故障、未授权、局部关闭）压缩成短文案用警告色显示，
                    // 不丢原来的提示；正常开/关只写“已开启/未开启”。
                    val skipStatus: Pair<String, Color?> =
                        when {
                            platform.serviceEnabled ->
                                stringResource(Res.string.home_status_on) to null
                            serviceWarning ->
                                serviceSubtitle to MaterialTheme.colorScheme.error
                            else -> stringResource(Res.string.home_status_off) to null
                        }
                    FeatureSquare(
                        modifier = Modifier.weight(1f),
                        height = squareHeight,
                        imageVector = GkIcons.SkipNext,
                        title = stringResource(Res.string.skip_ads_title),
                        status = skipStatus.first,
                        statusColor = skipStatus.second,
                        checked = platform.serviceEnabled,
                        onCheckedChange = { enabled ->
                            when (
                                val route =
                                    platform.authorizationRoute(
                                        enabled,
                                        store,
                                    )
                            ) {
                                PrivilegeServiceRoute -> vm.setShowRestrictionDetails(true)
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
                        height = squareHeight,
                        imageVector = GkIcons.VolumeUp,
                        title = stringResource(Res.string.voice_notify_title),
                        status = voiceStatus.first,
                        statusColor = voiceStatus.second,
                        // 开关表示“运行中且未暂停”：未授权时显示关，点开去系统授权页；
                        // 已授权且在跑时点按切换暂停/恢复；已授权但还没跑起来时不跳
                        // 设置页（权限已经是开的），只提示等系统绑定。
                        checked = listenerEnabled && isRunning && !isSuspended,
                        onCheckedChange = {
                            if (!listenerEnabled) {
                                openListenerSettings()
                            } else if (!isRunning) {
                                ToastUtils.show(
                                    Res.string.voice_notify_status_starting.getSync(),
                                )
                            } else if (
                                toggleVoiceNotifySuspend() == PlatformResult.Unsupported
                            ) {
                                ToastUtils.show(
                                    Res.string.platform_action_unsupported.getSync(),
                                )
                            }
                        },
                    )
                    CallDndSquare(
                        modifier = Modifier.weight(1f),
                        height = squareHeight,
                        snapshot = callDndSnapshot,
                        onClick = { mainVm.navigator.navigate(CallDndRoute) },
                    )
                }
                if (callDndSnapshot.state == CallDndFeatureState.Off) {
                    Text(
                        text = stringResource(Res.string.home_call_dnd_hint_line),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    )
                }
                Spacer(Modifier.weight(0.8f))
                Spacer(Modifier.height(sectionGap))
                PermissionWorkModeBar(
                    permissionsReady = remainingPermissions == 0,
                    automatorMode = automatorMode,
                    onOpenPermissions = { mainVm.navigator.navigate(PermissionSetupRoute) },
                    onOpenWorkMode = { mainVm.navigator.navigate(WorkModeRoute) },
                )
                if (automatorMode == AutomatorMode.A11y) {
                    Text(
                        text = stringResource(Res.string.home_work_mode_a11y_hint),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(top = sectionGap),
                    )
                }
            }
        }
    }
}

/** 胶囊下面一行：省下的时间和订阅更新状态，数值和状态都取现有数据。 */
@Composable
private fun SavedAndSubsLine(
    todayCount: Loadable<Int>,
    heroSubItem: li.gkd.db.SubsItem?,
    heroSubRaw: li.gkd.app.subscription.RawSubscription?,
) {
    val parts = mutableListOf<String>()
    val countValue = (todayCount as? Loadable.Ready)?.value
    if (countValue != null) {
        // 省下的时间：每次跳过按 5 秒算，不足 60 秒显示秒，否则显示分钟（向下取整）。
        val savedSeconds = countValue * 5
        val savedText =
            if (savedSeconds < 60) {
                stringResource(Res.string.today_saved_seconds, savedSeconds.toString())
            } else {
                stringResource(
                    Res.string.today_saved_minutes,
                    (savedSeconds / 60).toString(),
                )
            }
        parts += stringResource(Res.string.today_saved_label) + " " + savedText
    }
    // 快照缺失时不显示裸 id：667 有固定名可以显示，其余订阅等快照回来再显示。
    if (heroSubItem != null && (heroSubItem.id == 667L || heroSubRaw != null)) {
        parts +=
            subsDisplayName(heroSubItem.id, heroSubRaw) +
                " " +
                subsUpdateText(heroSubItem.mtime)
    }
    if (parts.isNotEmpty()) {
        Text(
            text = parts.joinToString(" · "),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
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
            Modifier.fillMaxWidth().padding(bottom = itemHorizontalPadding / 2).semantics(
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
    height: Dp,
    imageVector: ImageVector,
    title: String,
    status: String,
    statusColor: Color?,
    onClick: () -> Unit,
    bottom: @Composable () -> Unit,
) {
    Card(
        modifier =
            modifier.height(height).semantics(mergeDescendants = true) {
                this.onClick(label = title, action = null)
            },
        shape = RoundedCornerShape(20.dp),
        colors = homeCardColors,
        border = homeCardBorder,
        onClick = onClick,
    ) {
        Column(
            Modifier.fillMaxSize().padding(if (height < 150.dp) 10.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (height < 150.dp) 4.dp else 6.dp),
        ) {
            GkIcon(
                imageVector = imageVector,
                modifier =
                    Modifier.clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(if (height < 150.dp) 6.dp else 8.dp)
                        .size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
                contentDescription = null,
            )
            Text(text = title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                text = status,
                fontSize = 12.sp,
                color = statusColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.weight(1f))
            bottom()
        }
    }
}

/** 跳广告、通知朗读方块：底部是开关，行为和原来的开关一样。 */
@Composable
private fun FeatureSquare(
    modifier: Modifier,
    height: Dp,
    imageVector: ImageVector,
    title: String,
    status: String,
    statusColor: Color?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    FeatureSquareShell(
        modifier = modifier,
        height = height,
        imageVector = imageVector,
        title = title,
        status = status,
        statusColor = statusColor,
        onClick = { onCheckedChange(!checked) },
    ) {
        GkSwitch(checked = checked, onCheckedChange = null)
    }
}

/** 来电免打扰方块：整块进入功能页，不放开关，底部显示“去设置 ›”。 */
@Composable
private fun CallDndSquare(
    modifier: Modifier,
    height: Dp,
    snapshot: CallDndUiSnapshot,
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
        height = height,
        imageVector = GkIcons.PhoneDisabled,
        title = stringResource(Res.string.call_dnd_title),
        status = status.first,
        statusColor = status.second,
        onClick = onClick,
    ) {
        Text(
            text = stringResource(Res.string.home_go_settings),
            fontSize = 13.sp,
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
 * 横向信息条：左边盾牌图标加“权限已齐”（权限没齐时不显示左边），
 * 右边“工作模式 · 当前模式 ›”，点右边进入工作模式页。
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
            else Res.string.home_work_mode_a11y,
        )
    val workModeText =
        stringResource(Res.string.work_mode_title) + " · " + modeName + " ›"
    Card(
        modifier = Modifier.fillMaxWidth().height(56.dp),
        shape = RoundedCornerShape(20.dp),
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (permissionsReady) {
                Row(
                    modifier =
                        Modifier.clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenPermissions)
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GkIcon(
                        imageVector = GkIcons.VerifiedUser,
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.primary,
                        contentDescription = null,
                    )
                    Text(
                        text = stringResource(Res.string.home_permissions_ready),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = workModeText,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier.clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onOpenWorkMode)
                        .padding(vertical = 8.dp, horizontal = 4.dp),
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
