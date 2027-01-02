package li.gkd.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.model.findOption
import li.gkd.app.permission.AppPermission
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.settings.AutomatorMode
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.navigation.RestrictedSettingsRoute
import li.gkd.app.ui.navigation.WorkModeRoute
import li.gkd.app.ui.component.GkExpandableSection
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.GlassPrimaryButton
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkTextSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.observeSpeakRunning
import li.gkd.app.ui.platform.requestSpeakRebindManual
import li.gkd.app.ui.platform.switchAutomator
import li.gkd.app.ui.platform.openA11ySettings
import li.gkd.app.ui.platform.openAppDetails
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.share.launchUi
import li.gkd.app.ui.share.launchUiAction
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** 权限归属：跳广告与朗读各看各的，不用朗读的人不用开通知使用权。 */
enum class PermissionOwner {
    SkipAds,
    Speak,
}

/**
 * 无障碍引导三态：未开、开关已开但服务没绑定、已就绪。
 * 已开未绑定时再教“打开开关”是死胡同——开关本来就开着，
 * 必须换故障文案教先关再开，让系统重新绑定服务。
 */
enum class A11ySetupState {
    NotEnabled,
    EnabledNotBound,
    Ready,
}

fun a11ySetupState(a11yEnabled: Boolean, a11yReady: Boolean): A11ySetupState =
    when {
        // 真绑定是事实源：服务已连上就算就绪，不看名单勾没勾。
        a11yReady -> A11ySetupState.Ready
        a11yEnabled -> A11ySetupState.EnabledNotBound
        else -> A11ySetupState.NotEnabled
    }

/**
 * 引导页“开启 N 项权限”，按功能拆开：
 * - 跳广告（PermissionSetupRoute）：无障碍（仅工作模式选“无障碍”时）+ 电池；
 *   选“自动化”时点击滑动走特权服务，不需要主无障碍，改显示特权服务步，
 *   特权没连上不算全部就绪。
 * - 朗读（SpeakPermissionSetupRoute）：只通知使用权。
 * - 电池/自启动归首页保活引导（boss 定留首页），朗读页不重复一份；
 *   跳广告引导保留电池步，因为跳广告后台运行也要它。
 * - 首次打开只按跳广告权限自动进本页（AppOverlayHost），不逼开朗读权限。
 * - 底部没齐时显示“还有 %1$s 项条件未完成”，全齐了显示“全部就绪”加“返回首页”
 */
@Composable
fun PermissionSetupPage(owner: PermissionOwner = PermissionOwner.SkipAds) {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    val platform = dashboardPlatformState()
    RefreshPermissions()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val listenerEnabled = notificationListenerEnabled()
    val speakRunning by observeSpeakRunning()
        .collectAsStateWithLifecycle()
    val batteryUnrestricted = ignoresBatteryOptimizations()
    // 主无障碍服务只在工作模式选了“无障碍”时才要求，且只归跳广告；
    // 选“自动化”时要求特权服务连上，没连不能报全部就绪。
    val automatorMode = AutomatorMode.entries.findOption(store.automatorMode)
    val a11yRequired =
        owner == PermissionOwner.SkipAds && automatorMode == AutomatorMode.A11y
    val privilegeRequired =
        owner == PermissionOwner.SkipAds && automatorMode == AutomatorMode.Automation
    val listenerRequired = owner == PermissionOwner.Speak
    val batteryRequired = owner == PermissionOwner.SkipAds
    // 权限齐了开关没开也不会跳：跳广告开关算一步，
    // 不再假报全部就绪。
    val skipSwitchRequired = owner == PermissionOwner.SkipAds
    val total =
        listOf(
            a11yRequired, privilegeRequired, listenerRequired,
            batteryRequired, skipSwitchRequired,
        ).count { it }
    // 无障碍数真绑定（a11yReady），与自动引导、首页胶囊同一口径：
    // 名单勾着但服务没绑上时引导页不能显示剩余 0/全部就绪。
    val remaining =
        listOfNotNull(
                if (a11yRequired) platform.a11yReady else null,
                if (privilegeRequired) platform.privilegeReady else null,
                // 授权了但服务没连上不算就绪。
                if (listenerRequired) {
                    listenerEnabled && speakRunning
                } else {
                    null
                },
                if (batteryRequired) batteryUnrestricted else null,
                if (skipSwitchRequired) store.enableAutomator else null,
            )
            .count { !it }
    GkScaffold(
        topBar = {
            GkTopAppBar(
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                navigationIcon = {
                    GkIconButton(
                        imageVector = GkIcons.ArrowBack,
                        onClick = mainVm.navigator::pop,
                    )
                },
                title = {
                    Text(
                        stringResource(
                            Res.string.setup_permissions_title,
                            total.toString(),
                        ),
                    )
                },
            )
        },
        bottomBar = {
            BottomAppBar(
                containerColor = dialogFillColor,
                windowInsets =
                    LocalHomeNavigationInsets.current ?: BottomAppBarDefaults.windowInsets,
            ) {
                Text(
                    text =
                        if (remaining == 0)
                            stringResource(Res.string.setup_all_ready)
                        else
                            stringResource(
                                Res.string.partial_disable_remaining,
                                remaining.toString(),
                            ),
                    modifier = Modifier.weight(1f).padding(horizontal = itemHorizontalPadding),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = mainVm.navigator::pop) {
                    Text(
                        text =
                            stringResource(
                                if (remaining == 0) Res.string.setup_back_home
                                else Res.string.setup_later,
                            ),
                    )
                }
            }
        },
    ) { contentPadding ->
        Column(
            Modifier.fillMaxSize()
                .then(Modifier.glassBackdrop())
                .padding(contentPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = itemHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
        ) {
            if (remaining == 0) {
                SetupTryItCard(modifier = Modifier.padding(top = 16.dp))
            }
            Text(
                text = stringResource(Res.string.setup_permissions_subtitle),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                text = stringResource(Res.string.setup_guide_notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            LinearProgressIndicator(
                progress = { (total - remaining) / total.toFloat() },
                modifier = Modifier.fillMaxWidth(),
                trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
            )
            if (a11yRequired) {
                // 按三态给文案：未开教打开开关；已开未绑定换故障文案
                // 教先关再开（按钮也改“去重新开启”）；已就绪打勾，
                // 说明与步骤不再显示。
                val a11yState =
                    a11ySetupState(
                        a11yEnabled = platform.a11yEnabled,
                        a11yReady = platform.a11yReady,
                    )
                val a11yFault = a11yState == A11ySetupState.EnabledNotBound
                SetupStepCard(
                    step = 1,
                    imageVector = GkIcons.Memory,
                    title = stringResource(Res.string.a11y_service_label),
                    description =
                        stringResource(
                            if (a11yFault) Res.string.setup_a11y_fault_why
                            else Res.string.setup_a11y_why,
                        ),
                    purpose = stringResource(Res.string.setup_purpose_a11y),
                    satisfied = a11yState == A11ySetupState.Ready,
                    onEnable = ::openA11ySettings,
                    howTo =
                        stringResource(
                            if (a11yFault) Res.string.setup_a11y_fault_how
                            else Res.string.setup_a11y_how,
                        ),
                    howLabel = stringResource(Res.string.setup_how_to),
                    enableLabel =
                        if (a11yFault)
                            stringResource(Res.string.setup_a11y_reenable)
                        else null,
                    onRestrictedClick = {
                        mainVm.navigator.navigate(RestrictedSettingsRoute)
                    },
                )
            }
            if (privilegeRequired) {
                SetupStepCard(
                    step = 1,
                    imageVector = GkIcons.Memory,
                    title = stringResource(Res.string.privilege_service),
                    description = stringResource(Res.string.setup_privilege_why),
                    purpose = stringResource(Res.string.setup_purpose_a11y),
                    satisfied = platform.privilegeReady,
                    onEnable = {
                        mainVm.navigator.navigate(PrivilegeServiceRoute)
                    },
                    howTo = stringResource(Res.string.setup_privilege_how),
                    howLabel = stringResource(Res.string.setup_how_to),
                )
            }
            if (privilegeRequired) {
                // 安卓 10 及以下没有无线调试配对：给无障碍退路，
                // 不让新装用户卡死在配对这一步。不计入步数。
                SetupStepCard(
                    step = 1,
                    imageVector = GkIcons.Memory,
                    title = stringResource(
                        Res.string.setup_a11y_fallback_title,
                    ),
                    description = stringResource(
                        Res.string.setup_a11y_fallback_why,
                    ),
                    purpose = stringResource(Res.string.setup_purpose_a11y),
                    satisfied = false,
                    onEnable = {
                        mainVm.navigator.navigate(WorkModeRoute)
                    },
                    howTo = stringResource(
                        Res.string.setup_a11y_fallback_how,
                    ),
                    howLabel = stringResource(Res.string.setup_how_to),
                )
            }
            if (skipSwitchRequired) SetupStepCard(
                step = total - 1,
                imageVector = GkIcons.Bolt,
                title = stringResource(Res.string.setup_skip_switch_title),
                description = stringResource(
                    Res.string.setup_skip_switch_why,
                ),
                purpose = stringResource(Res.string.setup_purpose_a11y),
                satisfied = store.enableAutomator,
                onEnable = { switchAutomator() },
                howTo = stringResource(Res.string.setup_skip_switch_how),
                howLabel = stringResource(Res.string.setup_how_to),
            )
            if (listenerRequired) SetupStepCard(
                step = 1,
                imageVector = GkIcons.Notifications,
                title = stringResource(Res.string.notification_listener_label),
                description = stringResource(
                    if (listenerEnabled && !speakRunning) {
                        Res.string.setup_listener_not_connected_why
                    } else {
                        Res.string.setup_listener_why
                    },
                ),
                purpose = stringResource(Res.string.setup_purpose_listener),
                satisfied = listenerEnabled && speakRunning,
                onEnable = {
                    if (listenerEnabled && !speakRunning) {
                        requestSpeakRebindManual()
                    } else if (
                        host.openNotificationListenerSettings() == PlatformResult.Unsupported
                    ) {
                        ToastUtils.show(Res.string.platform_action_unsupported.getSync())
                    }
                },
                howTo = stringResource(Res.string.setup_listener_how),
                howLabel = stringResource(Res.string.setup_how_to),
                tip = stringResource(Res.string.setup_listener_tip),
                onRestrictedClick = {
                    mainVm.navigator.navigate(RestrictedSettingsRoute)
                },
            )
            if (batteryRequired) SetupStepCard(
                step = total,
                imageVector = GkIcons.Bolt,
                title = stringResource(Res.string.battery_unrestricted_label),
                description = stringResource(Res.string.setup_battery_why),
                purpose = stringResource(Res.string.setup_purpose_battery),
                // 电池状态还没回来（null）时不计入未完成数，步骤卡也先不打勾。
                satisfied = batteryUnrestricted == true,
                onEnable =
                    mainVm.scope.launchUiAction {
                        mainVm.permissions.ensurePermissions(
                            AppPermission.IgnoreBatteryOptimizations,
                        )
                    },
                howTo = stringResource(Res.string.setup_battery_how),
                howLabel = stringResource(Res.string.setup_how_to_battery),
            )
            // 自启动卡：只做引导，不编号、不计入权限数量和进度条、不显示打勾，
            // 应用读不到这个开关。
            if (batteryRequired) SetupAutostartCard(onOpenAppDetails = ::openAppDetails)
            GkPageBottomSpace()
        }
    }
}

@Composable
private fun SetupStepCard(
    step: Int,
    imageVector: ImageVector,
    title: String,
    description: String,
    purpose: String,
    satisfied: Boolean,
    onEnable: () -> Unit,
    howTo: String,
    howLabel: String,
    tip: String? = null,
    // 按钮文案覆盖（如无障碍已开未绑定时的“去重新开启”），
    // 不传用默认“去开启”。
    enableLabel: String? = null,
    onRestrictedClick: (() -> Unit)? = null,
) {
    var howExpanded by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(itemVerticalPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (satisfied) {
                    GkIcon(
                        imageVector = GkIcons.Check,
                        modifier =
                            Modifier.clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .padding(8.dp)
                                .size(24.dp),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        contentDescription = null,
                    )
                } else {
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
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "$step $title",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = purpose,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (satisfied) {
                        Text(
                            text = stringResource(Res.string.permission_done),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (!satisfied) {
                if (onRestrictedClick != null) {
                    Text(
                        text = stringResource(Res.string.setup_restricted_link),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier =
                            Modifier.fillMaxWidth()
                                .clickable(onClick = onRestrictedClick)
                                .padding(top = 4.dp),
                    )
                }
                GlassPrimaryButton(
                    onClick = onEnable,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = enableLabel ?: stringResource(Res.string.go_enable))
                }
                GkExpandableSection(
                    expanded = howExpanded,
                    onToggle = { howExpanded = !howExpanded },
                    header = { indicator ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = howLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            indicator()
                        }
                    },
                ) {
                    Text(
                        text = howTo,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (tip != null) {
                    Text(
                        text = tip,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** “试一试”卡：权限全齐时出现在引导页顶部，告诉用户怎么验证功能生效。 */
@Composable
private fun SetupTryItCard(modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(itemVerticalPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GkIcon(
                    imageVector = GkIcons.PlayArrow,
                    modifier =
                        Modifier.clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .padding(8.dp)
                            .size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                    contentDescription = null,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(Res.string.setup_try_it_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(Res.string.setup_try_it_text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 自启动卡：跟引导卡同款样式，不编号、不计入权限数量和进度条、不显示打勾。 */
@Composable
private fun SetupAutostartCard(onOpenAppDetails: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(itemVerticalPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GkIcon(
                    imageVector = GkIcons.PlayArrow,
                    modifier =
                        Modifier.clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .padding(8.dp)
                            .size(24.dp),
                    tint = MaterialTheme.colorScheme.primary,
                    contentDescription = null,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(Res.string.setup_autostart_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(Res.string.setup_autostart_why),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            GlassPrimaryButton(
                onClick = onOpenAppDetails,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = stringResource(Res.string.permission_open_settings))
            }
            Text(
                text = stringResource(Res.string.setup_autostart_tip),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}


