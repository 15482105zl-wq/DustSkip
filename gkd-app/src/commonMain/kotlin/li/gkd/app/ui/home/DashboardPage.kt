package li.gkd.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import li.gkd.app.META
import li.gkd.app.model.findOption
import li.gkd.app.network.AppLinks
import li.gkd.app.subscription.RawSubscription
import li.gkd.db.SubsItem
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.rule.RuleGroupSummary
import li.gkd.app.settings.AutomatorMode
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.state.Loadable
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkPermissionRestrictionDialog
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.component.rememberColumnScrollState
import li.gkd.app.ui.icon.GkDustanLogo
import li.gkd.app.ui.platform.SystemActionFeedback
import li.gkd.app.ui.navigation.ActionLogRoute
import li.gkd.app.ui.navigation.CallDndRoute
import li.gkd.app.ui.settings.CallDndFeatureState
import li.gkd.app.ui.settings.CallDndSimSelection
import li.gkd.app.ui.settings.CallDndUiSnapshot
import li.gkd.app.ui.settings.callDndStateFlow
import li.gkd.app.ui.navigation.PermissionSetupRoute
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.navigation.WorkModeRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeVoiceNotifyRunning
import li.gkd.app.ui.platform.observeVoiceNotifySuspended
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.switchAutomator
import li.gkd.app.ui.platform.toggleVoiceNotifySuspend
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

/** 首页顶部 hero 卡：浅绿磨砂卡 + 绿渐变 D + 深绿字（按批准的设计预览）。上半部分是状态和订阅，下半部分是今日跳过次数和省下的时间，加载中时下半部分和分隔线都不显示，加载失败时显示占位“—”。 */
@Composable
private fun HeroCard(
    status: String,
    serviceEnabled: Boolean,
    todayCount: Loadable<Int>,
    heroSubItem: SubsItem?,
    heroSubRaw: RawSubscription?,
    onOpenActionLog: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                GkDustanLogo(modifier = Modifier.size(64.dp))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier =
                                Modifier.size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (serviceEnabled) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outline,
                                    ),
                        )
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // 快照缺失时不显示裸 id：667 有固定名可以显示，其余订阅等快照回来再显示这行。
                    if (heroSubItem != null && (heroSubItem.id == 667L || heroSubRaw != null)) {
                        Text(
                            text =
                                stringResource(
                                    Res.string.subs_update_line,
                                    subsDisplayName(heroSubItem.id, heroSubRaw),
                                    subsUpdateText(heroSubItem.mtime),
                                ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (todayCount is Loadable.Ready || todayCount is Loadable.Failure) {
                val actionLogLabel = stringResource(Res.string.action_log_open)
                // 省下的时间：每次跳过按 5 秒算，不足 60 秒显示秒，否则显示分钟（向下取整）。
                // 加载失败时次数和省下的时间都显示占位“—”。
                val countValue = (todayCount as? Loadable.Ready)?.value
                val savedSeconds = (countValue ?: 0) * 5
                val savedText =
                    if (countValue == null) {
                        "—"
                    } else if (savedSeconds < 60) {
                        stringResource(
                            Res.string.today_saved_seconds,
                            savedSeconds.toString(),
                        )
                    } else {
                        stringResource(
                            Res.string.today_saved_minutes,
                            (savedSeconds / 60).toString(),
                        )
                    }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth()) {
                    Row(
                        modifier =
                            Modifier.weight(1f)
                                .semantics(mergeDescendants = true) {
                                    this.onClick(
                                        label = actionLogLabel,
                                        action = null,
                                    )
                                }
                                .clickable(onClick = onOpenActionLog),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text =
                                stringResource(
                                    Res.string.today_skipped_count,
                                    countValue?.toString() ?: "—",
                                ),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        GkIcon(
                            imageVector = GkIcons.KeyboardArrowRight,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            contentDescription = null,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(Res.string.today_saved_label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = savedText,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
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
    val serviceSubtitle = stringResource(platform.subtitle(store))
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
    // 一个都没开着时不显示订阅行（HeroCard 里 heroSubItem 为空就不画这行）。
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
        Column(
            Modifier.fillMaxSize()
                .then(Modifier.glassBackdrop())
                .verticalScroll(scroll.scrollState)
                .padding(padding)
                .padding(horizontal = itemHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
        ) {
            val callDndSnapshot by callDndStateFlow().collectAsStateWithLifecycle()
            if (
                callDndSnapshot.state == CallDndFeatureState.On ||
                    callDndSnapshot.state == CallDndFeatureState.PendingRestore
            ) {
                Card(
                    modifier =
                        Modifier.fillMaxWidth()
                            .clickable { mainVm.navigator.navigate(CallDndRoute) },
                    shape = MaterialTheme.shapes.large,
                    colors =
                        CardDefaults.cardColors(
                            containerColor = Color(0xFF22C55E).copy(alpha = 0.15f),
                        ),
                ) {
                    Text(
                        text =
                            stringResource(
                                if (callDndSnapshot.state == CallDndFeatureState.On) {
                                    Res.string.call_dnd_home_banner_on
                                } else {
                                    Res.string.call_dnd_home_banner_pending
                                },
                                callDndSimLabel(callDndSnapshot),
                            ),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            HeroCard(
                status = serviceSubtitle,
                serviceEnabled = platform.serviceEnabled,
                todayCount = todayCount,
                heroSubItem = heroSubItem,
                heroSubRaw = heroSubRaw,
                onOpenActionLog = { mainVm.navigator.navigate(ActionLogRoute()) },
            )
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
            // 权限没齐时把权限卡提到开关卡上方当第一步；齐了放回开关卡下面。
            if (remainingPermissions > 0) {
                PermissionGuideCard(
                    remainingPermissions = remainingPermissions,
                    onClick = { mainVm.navigator.navigate(PermissionSetupRoute) },
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
            ) {
                HomeToggleCard(
                    modifier = Modifier.weight(1f),
                    imageVector = GkIcons.SkipNext,
                    title = stringResource(Res.string.skip_ads_title),
                    subtitle =
                        if (platform.serviceEnabled) {
                            // 副标题按实际在跑的服务写：自动化在跑写“自动化已开启”，
                            // 无障碍在跑写“无障碍已开启”，避免过渡期与 hero 的状态文案打架。
                            when {
                                platform.automationRunning ->
                                    stringResource(Res.string.skip_ads_automation_enabled)
                                platform.a11yRunning ->
                                    stringResource(Res.string.skip_ads_enabled)
                                else -> serviceSubtitle
                            }
                        } else serviceSubtitle,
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
                HomeToggleCard(
                    modifier = Modifier.weight(1f),
                    imageVector = GkIcons.VolumeUp,
                    title = stringResource(Res.string.voice_notify_title),
                    // 副标题按“运行中 / 已暂停 / 未授权”三态写，与开关 checked
                    //（运行中且未暂停）对齐：已授权但服务还没跑起来时单独写
                    //“服务正在启动”，不再写“通知使用权已开启”误导人。
                    subtitle =
                        when {
                            !listenerEnabled ->
                                stringResource(Res.string.voice_notify_disabled)
                            isSuspended && isRunning ->
                                stringResource(Res.string.voice_notify_suspended)
                            isRunning ->
                                stringResource(Res.string.voice_notify_running)
                            else -> stringResource(Res.string.voice_notify_starting)
                        },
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
            }
            CallDndHomeCard(
                snapshot = callDndSnapshot,
                onClick = { mainVm.navigator.navigate(CallDndRoute) },
            )
            if (remainingPermissions == 0) {
                PermissionGuideCard(
                    remainingPermissions = remainingPermissions,
                    onClick = { mainVm.navigator.navigate(PermissionSetupRoute) },
                )
            }
            // 首页只留一张工作模式卡，显示当前模式，点开进工作模式页切换。
            WorkModeCard(
                automatorMode = automatorMode,
                onClick = { mainVm.navigator.navigate(WorkModeRoute) },
            )
            GkPageBottomSpace()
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

/** 首页两张开关卡：上面图标 + 开关，下面标题 + 副标题。 */
@Composable
private fun HomeToggleCard(
    modifier: Modifier,
    imageVector: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val toggleLabel = stringResource(Res.string.item_toggle_description, title)
    Card(
        modifier =
            modifier.semantics(mergeDescendants = true) {
                this.onClick(label = toggleLabel, action = null)
            },
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
        onClick = { onCheckedChange(!checked) },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(itemVerticalPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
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
                Spacer(modifier = Modifier.weight(1f))
                GkSwitch(
                    checked = checked,
                    onCheckedChange = null,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 首页来电免打扰卡：整卡进入功能页，不放开关，副标题随状态变化。 */
@Composable
private fun CallDndHomeCard(
    snapshot: CallDndUiSnapshot,
    onClick: () -> Unit,
) {
    val title = stringResource(Res.string.call_dnd_title)
    val subtitle =
        when (snapshot.state) {
            CallDndFeatureState.On -> {
                val deadline = snapshot.autoOffAtMillis
                if (deadline == null) {
                    stringResource(Res.string.call_dnd_home_subtitle_on)
                } else {
                    stringResource(
                        Res.string.call_dnd_home_subtitle_on_at,
                        formatHomeClock(deadline),
                    )
                }
            }
            CallDndFeatureState.PendingRestore ->
                stringResource(Res.string.call_dnd_home_subtitle_pending)
            else -> stringResource(Res.string.call_dnd_home_subtitle_off)
        }
    Card(
        modifier =
            Modifier.fillMaxWidth().semantics {
                this.onClick(label = title, action = null)
            },
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
        onClick = onClick,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(itemVerticalPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GkIcon(
                    imageVector = GkIcons.PhoneDisabled,
                    modifier =
                        Modifier.clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .padding(8.dp)
                            .size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                    contentDescription = null,
                )
                Spacer(modifier = Modifier.weight(1f))
                GkIcon(
                    imageVector = GkIcons.KeyboardArrowRight,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    contentDescription = null,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color =
                    if (snapshot.state == CallDndFeatureState.PendingRestore) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        }
    }
}

private fun formatHomeClock(millis: Long): String {
    val nowMillis = System.currentTimeMillis()
    val dayFormat = SimpleDateFormat("yyyyMMdd", Locale.US)
    val sameDay = dayFormat.format(Date(nowMillis)) == dayFormat.format(Date(millis))
    val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
}

/** 首页权限卡：没齐时标题“第一步：开启权限”、副标题“还差 N 项，点这里一步步开启”；齐了缩成一行“权限已齐”，点开都进引导页。 */
@Composable
private fun PermissionGuideCard(
    remainingPermissions: Int,
    onClick: () -> Unit,
) {
    val label =
        if (remainingPermissions > 0) stringResource(Res.string.home_permissions_first_step)
        else stringResource(Res.string.home_permissions_ready)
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
        IconTextCard(
            imageVector =
                if (remainingPermissions > 0) GkIcons.VerifiedUser else GkIcons.Check,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (remainingPermissions > 0) {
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
            }
            if (remainingPermissions > 0) {
                GkIcon(
                    imageVector = GkIcons.KeyboardArrowRight,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    contentDescription = null,
                )
            }
        }
    }
}

/** 首页工作模式卡：只显示当前选的工作模式，点开进工作模式页切换。 */
@Composable
private fun WorkModeCard(
    automatorMode: AutomatorMode,
    onClick: () -> Unit,
) {
    val modeName =
        stringResource(
            if (automatorMode == AutomatorMode.Automation) Res.string.home_work_mode_automation
            else Res.string.home_work_mode_a11y,
        )
    val title = stringResource(Res.string.work_mode_title)
    Card(
        modifier =
            Modifier.fillMaxWidth().semantics {
                this.onClick(
                    label = title,
                    action = null,
                )
            },
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
        onClick = onClick,
    ) {
        IconTextCard(imageVector = GkIcons.AutoMode) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = modeName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (automatorMode == AutomatorMode.A11y) {
                    Text(
                        text = stringResource(Res.string.home_work_mode_a11y_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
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
