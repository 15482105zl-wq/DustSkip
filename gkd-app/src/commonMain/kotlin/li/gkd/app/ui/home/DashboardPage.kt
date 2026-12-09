package li.gkd.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import li.gkd.app.META
import li.gkd.app.model.findOption
import li.gkd.app.permission.AppPermission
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
import li.gkd.app.ui.component.GkTooltipIconButtonBox
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.component.rememberColumnScrollState
import li.gkd.app.ui.icon.GkPrivilegeConnectionIcon
import li.gkd.app.ui.navigation.ActionLogRoute
import li.gkd.app.ui.navigation.PermissionSetupRoute
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.navigation.WorkModeRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.openA11ySettings
import li.gkd.app.ui.platform.openAppDetails
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.switchAutomator
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.share.launchUiAction
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.ui.subscription.SubsManageUiState
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.painterResource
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

/** 首页顶部 hero 卡：两个模式下都保持暗色（黑底 + 银色 D 原图 + 白字，不改色）。 */
@Composable
private fun HeroCard(
    appName: String,
    status: String,
    todayCount: Loadable<Int>,
    subscriptionsState: Loadable<SubsManageUiState>,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = Color.Black),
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
                Image(
                    painter = painterResource(Res.drawable.dustan_d),
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = appName,
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                    )
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.7f),
                    )
                }
            }
            if (todayCount is Loadable.Ready) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(Res.string.today_skipped_label),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.7f),
                    )
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = todayCount.value.toString(),
                            style = MaterialTheme.typography.displayMedium,
                            color = Color.White,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(Res.string.count_times_suffix),
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                }
            }
            val sub667 =
                subscriptionsState.value?.subItems?.firstOrNull { it.id == 667L }
            if (sub667 != null) {
                Text(
                    text = subscriptionUpdateLine(sub667.mtime),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.7f),
                )
            }
        }
    }
}

/** 订阅规则 667 的更新时间：是今天就写“今天已更新”，否则写真实日期。 */
@Composable
private fun subscriptionUpdateLine(mtime: Long): String {
    val zone = ZoneId.systemDefault()
    val updateDate = Instant.ofEpochMilli(mtime).atZone(zone).toLocalDate()
    return if (updateDate == LocalDate.now(zone)) {
        stringResource(Res.string.subs_rule_667_updated_today)
    } else {
        stringResource(
            Res.string.subs_rule_667_updated_on,
            updateDate.format(DateTimeFormatter.ISO_LOCAL_DATE),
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
    val batteryUnrestricted = ignoresBatteryOptimizations() == true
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
    val privilegeLabel = stringResource(platform.privilegeStatus.labelResource)
    val serviceSubtitle = stringResource(platform.subtitle(store))
    val openPrivilege = stringResource(Res.string.privilege_service_open)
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
    val requestBatteryUnrestricted =
        mainVm.scope.launchUiAction {
            mainVm.permissions.ensurePermissions(AppPermission.IgnoreBatteryOptimizations)
        }
    // 主无障碍服务只在工作模式选了“无障碍”时才要求：选了“自动化”时点击滑动走特权服务，
    // 系统还会自动关闭主无障碍服务（“当前应用使用自动化，无障碍将自动关闭”），
    // 所以自动化下无障碍那行不显示、也不计入未完成数。
    // 注意 a11yEnabled 只认主服务（标准/特权两个组件），自动化下的“伴生无障碍”
    // （SelectToSpeakServiceCompanion）是另一个服务，不算在这里。
    val a11yRequired =
        AutomatorMode.entries.findOption(store.automatorMode) == AutomatorMode.A11y
    val permissionTotal = if (a11yRequired) 3 else 2
    val remainingPermissions =
        listOfNotNull(
                if (a11yRequired) platform.a11yEnabled else null,
                listenerEnabled,
                batteryUnrestricted,
            )
            .count { !it }
    return ScaffoldExt(
        BottomNavItem.Dashboard,
        modifier = Modifier.gkTopAppBarScroll(scroll.scrollBehavior),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scroll.scrollBehavior,
                title = { Text(appName) },
                actions = {
                    GkTooltipIconButtonBox(privilegeLabel) {
                        IconButton(
                            onClick = { mainVm.navigator.navigate(PrivilegeServiceRoute) },
                            modifier =
                                Modifier.semantics {
                                    onClick(
                                        label = openPrivilege,
                                        action = null,
                                    )
                                },
                        ) {
                            GkPrivilegeConnectionIcon(
                                connected = connected,
                                contentDescription = privilegeLabel,
                                tint =
                                    if (
                                        platform.privilegeStatus ==
                                            DashboardPrivilegeStatus.DisconnectedDesired
                                    )
                                        MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        val isDark = LocalDarkTheme.current
        Column(
            Modifier.fillMaxSize()
                .then(if (isDark) Modifier else Modifier.lightGlassBackdrop())
                .verticalScroll(scroll.scrollState)
                .padding(padding)
                .padding(horizontal = itemHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
        ) {
            HeroCard(
                appName = appName,
                status = serviceSubtitle,
                todayCount = todayCount,
                subscriptionsState = subscriptionsState,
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
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
            ) {
                HomeToggleCard(
                    modifier = Modifier.weight(1f),
                    imageVector = GkIcons.SkipNext,
                    title = stringResource(Res.string.skip_ads_title),
                    subtitle =
                        if (platform.serviceEnabled) stringResource(Res.string.skip_ads_enabled)
                        else serviceSubtitle,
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
                    subtitle =
                        if (listenerEnabled) stringResource(Res.string.voice_notify_enabled)
                        else stringResource(Res.string.voice_notify_disabled),
                    checked = listenerEnabled,
                    // 系统通知使用权应用内改不了：开和关都跳系统设置页。
                    onCheckedChange = { openListenerSettings() },
                )
            }
            PermissionStatusCard(
                showA11y = a11yRequired,
                a11yEnabled = platform.a11yEnabled,
                listenerEnabled = listenerEnabled,
                batteryUnrestricted = batteryUnrestricted,
                onOpenA11ySettings = ::openA11ySettings,
                onOpenListenerSettings = openListenerSettings,
                // 未满足时直接弹系统“允许忽略电池优化？”确认框；
                // 已满足时点进去看应用详情（KeepAlivePage 同款做法）。
                onBatteryClick =
                    if (batteryUnrestricted) ::openAppDetails
                    else requestBatteryUnrestricted,
            )
            CompactLinkCard(
                onOpenActionLog = { mainVm.navigator.navigate(ActionLogRoute()) },
                workModeLabel =
                    stringResource(
                        AutomatorMode.entries.findOption(store.automatorMode).labelResource,
                    ),
                onOpenWorkMode = { mainVm.navigator.navigate(WorkModeRoute) },
            )
            if (remainingPermissions > 0) {
                PageItemCard(
                    GkIcons.VerifiedUser,
                    stringResource(
                        Res.string.setup_permissions_title,
                        permissionTotal.toString(),
                    ),
                    stringResource(
                        Res.string.partial_disable_remaining,
                        remainingPermissions.toString(),
                    ),
                    stringResource(
                        Res.string.setup_permissions_title,
                        permissionTotal.toString(),
                    ),
                    { mainVm.navigator.navigate(PermissionSetupRoute) },
                )
            }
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

/** 首页权限状态卡：三行权限，各显示已开启 / 去设置，点未满足的行跳对应系统设置。 */
@Composable
private fun PermissionStatusCard(
    showA11y: Boolean,
    a11yEnabled: Boolean,
    listenerEnabled: Boolean,
    batteryUnrestricted: Boolean,
    onOpenA11ySettings: () -> Unit,
    onOpenListenerSettings: () -> Unit,
    onBatteryClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = itemVerticalPadding / 2),
        ) {
            Text(
                text = stringResource(Res.string.permission_status_title),
                style = MaterialTheme.typography.titleMedium,
                modifier =
                    Modifier.padding(
                        horizontal = itemVerticalPadding,
                        vertical = itemVerticalPadding / 2,
                    ),
            )
            if (showA11y) {
                PermissionStatusRow(
                    label = stringResource(Res.string.a11y_service_label),
                    satisfied = a11yEnabled,
                    onClick = onOpenA11ySettings,
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = itemVerticalPadding))
            }
            PermissionStatusRow(
                label = stringResource(Res.string.notification_listener_label),
                satisfied = listenerEnabled,
                onClick = onOpenListenerSettings,
            )
            HorizontalDivider(modifier = Modifier.padding(horizontal = itemVerticalPadding))
            PermissionStatusRow(
                label = stringResource(Res.string.battery_unrestricted_label),
                satisfied = batteryUnrestricted,
                onClick = onBatteryClick,
            )
        }
    }
}

@Composable
private fun PermissionStatusRow(
    label: String,
    satisfied: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .clickable(
                    onClickLabel = stringResource(Res.string.permission_open_settings),
                    onClick = onClick,
                )
                .padding(
                    horizontal = itemVerticalPadding,
                    vertical = 10.dp,
                ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (satisfied) {
            GkIcon(
                imageVector = GkIcons.Check,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary,
                contentDescription = null,
            )
        } else {
            GkIcon(
                imageVector = GkIcons.KeyboardArrowRight,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                contentDescription = null,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Text(
            text =
                if (satisfied) stringResource(Res.string.turned_on)
                else stringResource(Res.string.permission_open_settings),
            style = MaterialTheme.typography.bodyMedium,
            color =
                if (satisfied) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.primary,
        )
    }
}

/**
 * 两行紧凑入口：全局触发记录 + 工作模式。
 * 触发记录卡拿掉后，全局触发记录（ActionLogRoute()）在首页再无入口，
 * 工作模式同理（ServiceStatusCard 底下的那行是唯一入口），所以这两行以紧凑形式保留。
 * 常驻通知开关不在这里：设置 → 保活里还有同一开关；活动记录也在高级设置里有入口。
 */
@Composable
private fun CompactLinkCard(
    onOpenActionLog: () -> Unit,
    workModeLabel: String,
    onOpenWorkMode: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column(Modifier.fillMaxWidth()) {
            CompactLinkRow(
                imageVector = GkIcons.History,
                title = stringResource(Res.string.action_log_title),
                subtitle = stringResource(Res.string.action_log_description),
                onClickLabel = stringResource(Res.string.action_log_open),
                onClick = onOpenActionLog,
            )
            HorizontalDivider(modifier = Modifier.padding(horizontal = itemVerticalPadding))
            CompactLinkRow(
                imageVector = GkIcons.AutoMode,
                title = stringResource(Res.string.work_mode_title),
                subtitle = workModeLabel,
                onClickLabel = stringResource(Res.string.work_mode_open),
                onClick = onOpenWorkMode,
            )
        }
    }
}

@Composable
private fun CompactLinkRow(
    imageVector: ImageVector,
    title: String,
    subtitle: String,
    onClickLabel: String,
    onClick: () -> Unit,
) {
    IconTextCard(
        imageVector = imageVector,
        modifier =
            Modifier.semantics(mergeDescendants = true) {}
                .clickable(onClickLabel = onClickLabel, onClick = onClick),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = subtitle,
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

@Composable
private fun PageItemCard(
    imageVector: ImageVector,
    title: String,
    subtitle: String,
    onClickLabel: String,
    onClick: () -> Unit,
) {
    Card(
        modifier =
            Modifier.fillMaxWidth().semantics {
                this.onClick(label = onClickLabel, action = null)
            },
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
        onClick = onClick,
    ) {
        IconTextCard(imageVector = imageVector) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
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
