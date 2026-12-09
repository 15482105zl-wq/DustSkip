package li.gkd.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import li.gkd.app.META
import li.gkd.app.notifreader.NotifReaderPlatform
import li.gkd.app.notifreader.enableNotifReaderWithSeed
import li.gkd.app.notifreader.toNotifReaderSettings
import li.gkd.app.resources.*
import li.gkd.app.rule.RuleGroupSummary
import li.gkd.app.rule.ruleGroupState
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.state.Loadable
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkGlassBackground
import li.gkd.app.ui.component.GkGlassButton
import li.gkd.app.ui.component.GkGlassCard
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
import li.gkd.app.ui.navigation.KeepAliveRoute
import li.gkd.app.ui.navigation.NotifReaderRoute
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.ui.platform.switchAutomator
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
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

@Composable
fun dashboardPage(
    vm: HomeViewModel,
): ScaffoldExt {
    val mainVm = MainViewModel.requireCurrent()
    val appName = META.appName
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val platform = dashboardPlatformState()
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
    val rules by ruleGroupState.collectAsStateWithLifecycle()
    val actionCount by SettingsRepository.actionCount.collectAsStateWithLifecycle()
    val notifSettings = store.toNotifReaderSettings()
    val notifAccess by NotifReaderPlatform.listenerAccessGranted.collectAsStateWithLifecycle()
    val notifConnected by NotifReaderPlatform.listenerConnected.collectAsStateWithLifecycle()
    val notifScope = rememberCoroutineScope()
    val scroll = rememberColumnScrollState()
    ResetPageScrollOnRequest(vm.homeState, BottomNavItem.Dashboard, scroll::resetScrollAndAwait)
    val privilegeLabel = stringResource(platform.privilegeStatus.labelResource)
    val openPrivilege = stringResource(Res.string.privilege_service_open)
    val connected = platform.privilegeStatus == DashboardPrivilegeStatus.Connected
    val toggleService: (Boolean) -> Unit = { enabled ->
        when (val route = platform.authorizationRoute(enabled, store)) {
            PrivilegeServiceRoute -> vm.setShowRestrictionDetails(true)
            null -> switchAutomator()
            else -> mainVm.navigator.navigate(route)
        }
    }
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
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            GkGlassBackground(Modifier.fillMaxSize())
            Column(
                Modifier.verticalScroll(scroll.scrollState)
                    .padding(horizontal = itemHorizontalPadding),
                verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
            ) {
                Column {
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
                    if (ignoresBatteryOptimizations() == false) {
                        DashboardWarningCard(
                            title = stringResource(Res.string.battery_optimization_ignore),
                            description =
                                stringResource(Res.string.battery_optimization_dashboard_notice),
                            onClickLabel = stringResource(Res.string.keep_alive_strategy_open),
                            onClick = { mainVm.navigator.navigate(KeepAliveRoute) },
                        )
                    }
                }
                // 跳广告：大状态卡（开关 + 一键开启/暂停）。
                GkGlassCard {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GkIcon(
                            imageVector = GkIcons.Bolt,
                            modifier =
                                Modifier.clip(CircleShape)
                                    .background(
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                    )
                                    .padding(10.dp)
                                    .size(24.dp),
                            tint = MaterialTheme.colorScheme.primary,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(itemHorizontalPadding))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text =
                                    if (platform.serviceEnabled) {
                                        stringResource(Res.string.home_guard_on)
                                    } else {
                                        stringResource(Res.string.home_guard_off)
                                    },
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                text = stringResource(platform.subtitle(store)),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GkSwitch(
                            checked = platform.serviceEnabled,
                            onCheckedChange = toggleService,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    GkGlassButton(
                        text =
                            if (platform.serviceEnabled) {
                                stringResource(Res.string.home_guard_disable)
                            } else {
                                stringResource(Res.string.home_guard_enable)
                            },
                        onClick = { toggleService(!platform.serviceEnabled) },
                        modifier = Modifier.fillMaxWidth(),
                        primary = !platform.serviceEnabled,
                    )
                }
                // 用量统计：跳过广告数 / 规则组 / 覆盖应用（只用 GKD 已有的数据，不编新口径）。
                GkGlassCard {
                    val groups = rules.value?.groups
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        StatCell(
                            modifier = Modifier.weight(1f),
                            value = actionCount.toString(),
                            label = stringResource(Res.string.home_stats_skipped),
                        )
                        StatCell(
                            modifier = Modifier.weight(1f),
                            value =
                                ((groups?.globalGroups?.size ?: 0) + (groups?.appGroupSize ?: 0))
                                    .toString(),
                            label = stringResource(Res.string.home_stats_groups),
                        )
                        StatCell(
                            modifier = Modifier.weight(1f),
                            value = (groups?.appSize ?: 0).toString(),
                            label = stringResource(Res.string.home_stats_apps),
                        )
                    }
                    if (rules is Loadable.Failure) {
                        Text(
                            stringResource(Res.string.data_load_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                // 通知朗读：开关 + 实时状态，点卡片进详细设置。
                GkGlassCard(
                    onClick = { mainVm.navigator.navigate(NotifReaderRoute) },
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GkIcon(
                            imageVector = GkIcons.Notifications,
                            modifier =
                                Modifier.clip(CircleShape)
                                    .background(
                                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.15f),
                                    )
                                    .padding(10.dp)
                                    .size(24.dp),
                            tint = MaterialTheme.colorScheme.secondary,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(itemHorizontalPadding))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(Res.string.notif_reader_title),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text =
                                    when {
                                        !notifSettings.enabled ->
                                            stringResource(Res.string.notif_reader_disabled)

                                        !notifAccess ->
                                            stringResource(
                                                Res.string.notif_reader_no_access_title,
                                            )

                                        !notifConnected ->
                                            stringResource(
                                                Res.string.notif_reader_listener_disconnected,
                                            )

                                        else ->
                                            stringResource(
                                                Res.string.notif_reader_listener_connected,
                                            )
                                    },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        GkSwitch(
                            checked = notifSettings.enabled,
                            onCheckedChange = { enabled ->
                                if (enabled) {
                                    notifScope.launch { enableNotifReaderWithSeed() }
                                } else {
                                    SettingsRepository.updateSettings {
                                        it.copy(notifReaderEnabled = false)
                                    }
                                }
                            },
                        )
                    }
                }
                GkPageBottomSpace()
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

@Composable
private fun StatCell(
    modifier: Modifier = Modifier,
    value: String,
    label: String,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
