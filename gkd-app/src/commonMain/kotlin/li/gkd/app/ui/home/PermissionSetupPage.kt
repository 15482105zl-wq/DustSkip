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
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import li.gkd.app.ui.navigation.RestrictedSettingsRoute
import li.gkd.app.ui.component.GkExpandableSection
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.GlassPrimaryButton
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.ignoresBatteryOptimizations
import li.gkd.app.ui.platform.notificationListenerEnabled
import li.gkd.app.ui.platform.openA11ySettings
import li.gkd.app.ui.platform.openAppDetails
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.platform.setStatusServiceEnabled
import li.gkd.app.ui.share.launchUiAction
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.stringResource

/**
 * 引导页“开启 N 项权限”：文案按 Cloud 复核结论第四节逐字写。
 * - 每步一句话为什么要 + “去开启”主按钮 + 默认折叠的“怎么开？”（第 3 步是“怎么设？”）
 * - 无障碍那步只在工作模式选了“无障碍”时显示：选了“自动化”时点击滑动走特权服务，
 *   不需要开主无障碍服务，系统还会自动把它关掉，所以那步不显示、计数与标题都按 2 项算
 * - 第 1、2 步的“开关是灰色的？看这里”进受限制的设置帮助页；第 2 步另有一行页面名字提示；
 *   第 3 步写电池通用说法，不写品牌专属行
 * - 首次打开且权限没齐时由 AppOverlayHost 直接进本页（见 setupGuideAutoShown），底部留“稍后再说”
 * - 底部没齐时显示“还有 %1$s 项条件未完成”，全齐了显示“全部就绪”加“返回首页”
 */
@Composable
fun PermissionSetupPage() {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    val platform = dashboardPlatformState()
    RefreshPermissions()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val listenerEnabled = notificationListenerEnabled()
    val batteryUnrestricted = ignoresBatteryOptimizations()
    // 和首页权限卡同款规则：主无障碍服务只在工作模式选了“无障碍”时才要求。
    val a11yRequired =
        AutomatorMode.entries.findOption(store.automatorMode) == AutomatorMode.A11y
    val total = if (a11yRequired) 3 else 2
    val remaining =
        listOfNotNull(
                if (a11yRequired) platform.a11yEnabled else null,
                listenerEnabled,
                batteryUnrestricted,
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
                SetupStepCard(
                    step = 1,
                    imageVector = GkIcons.Memory,
                    title = stringResource(Res.string.a11y_service_label),
                    description = stringResource(Res.string.setup_a11y_why),
                    purpose = stringResource(Res.string.setup_purpose_a11y),
                    satisfied = platform.a11yEnabled,
                    onEnable = ::openA11ySettings,
                    howTo = stringResource(Res.string.setup_a11y_how),
                    howLabel = stringResource(Res.string.setup_how_to),
                    onRestrictedClick = {
                        mainVm.navigator.navigate(RestrictedSettingsRoute)
                    },
                )
            }
            SetupStepCard(
                step = if (a11yRequired) 2 else 1,
                imageVector = GkIcons.Notifications,
                title = stringResource(Res.string.notification_listener_label),
                description = stringResource(Res.string.setup_listener_why),
                purpose = stringResource(Res.string.setup_purpose_listener),
                satisfied = listenerEnabled,
                onEnable = {
                    if (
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
            SetupStepCard(
                step = if (a11yRequired) 3 else 2,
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
            // vivo 必走清单：自启动、后台高耗电、锁定最近任务逐项勾完，
            // 应用读不到这三个开关状态，不计入权限数量和进度条，
            // 勾选只记在本页，帮用户逐项走完不漏项。
            // 常驻通知保活入口并在同一张卡里。
            SetupMustDoChecklistCard(
                statusRunning = platform.statusRunning,
                onEnable = { host.setStatusServiceEnabled(true) },
                onRequestNotification =
                    mainVm.scope.launchUiAction {
                        mainVm.permissions.ensurePermissions(AppPermission.Notification)
                    },
                onRequestOverlay =
                    mainVm.scope.launchUiAction {
                        mainVm.permissions.ensurePermissions(AppPermission.DrawOverlays)
                    },
                onOpenAppDetails = ::openAppDetails,
            )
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
                    Text(text = stringResource(Res.string.go_enable))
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

/** vivo 必走清单卡：三项逐项勾选，常驻通知保活入口并在卡内。 */
@Composable
private fun SetupMustDoChecklistCard(
    statusRunning: Boolean,
    onEnable: () -> Unit,
    onRequestNotification: () -> Unit,
    onRequestOverlay: () -> Unit,
    onOpenAppDetails: () -> Unit,
) {
    var checked by rememberSaveable { mutableStateOf(listOf(false, false, false)) }
    fun toggle(index: Int, value: Boolean) {
        checked = checked.toMutableList().also { it[index] = value }
    }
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
                    imageVector =
                        if (checked.all { it }) GkIcons.Check else GkIcons.PlayArrow,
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
                        text = stringResource(Res.string.setup_checklist_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(Res.string.setup_checklist_why),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            SetupChecklistItem(
                checked = checked[0],
                onCheckedChange = { toggle(0, it) },
                title = stringResource(Res.string.setup_checklist_autostart),
                how = stringResource(Res.string.setup_checklist_autostart_how),
            )
            SetupChecklistItem(
                checked = checked[1],
                onCheckedChange = { toggle(1, it) },
                title = stringResource(Res.string.setup_checklist_power),
                how = stringResource(Res.string.setup_checklist_power_how),
            )
            SetupChecklistItem(
                checked = checked[2],
                onCheckedChange = { toggle(2, it) },
                title = stringResource(Res.string.setup_checklist_lock),
                how = stringResource(Res.string.setup_checklist_lock_how),
            )
            GlassPrimaryButton(
                onClick = onOpenAppDetails,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = stringResource(Res.string.permission_open_settings))
            }
            Text(
                text = stringResource(Res.string.setup_keepalive_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(Res.string.setup_keepalive_why),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!statusRunning) {
                GlassPrimaryButton(
                    onClick = onEnable,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = stringResource(Res.string.persistent_notification_enable))
                }
            }
            TextButton(onClick = onRequestNotification) {
                Text(text = stringResource(Res.string.setup_keepalive_notification))
            }
            TextButton(onClick = onRequestOverlay) {
                Text(text = stringResource(Res.string.setup_keepalive_overlay))
            }
        }
    }
}

@Composable
private fun SetupChecklistItem(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    title: String,
    how: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Column(modifier = Modifier.weight(1f).padding(top = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = how,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
