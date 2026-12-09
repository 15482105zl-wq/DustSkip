package li.gkd.app.ui.home

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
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
import li.gkd.app.ui.platform.openRecents
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.share.launchUiAction
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * 引导页“开启 N 项权限”：结构和“还剩几项”的计数照 GKD 原版 BlockA11ySetupPage，
 * 三步的文案和点按行为分别照 GKD / VoiceNotify 原版，不自己编：
 * - 无障碍服务：WorkModePage 的两句（a11y_permission_grant、
 *   a11y_permission_regrant_description），点去开启跳无障碍设置（直达咱们服务那一行）。
 *   这步只在工作模式选了“无障碍”时显示：选了“自动化”时点击滑动走特权服务，
 *   不需要开主无障碍服务，系统还会自动把它关掉，所以那步不显示、计数与标题都按 2 项算。
 * - 通知使用权：VN 原版 MainScreen 的状态副标题
 *   （status_summary_notification_access_disabled），点去开启跳通知使用权设置（直达 VN 服务那一行）。
 * - 电池不限制：PermissionStates 的 purpose（permission_ignore_battery_optimization_description）
 *   + 首页提示卡文案（battery_optimization_dashboard_notice），点去开启直接弹系统
 *   “允许忽略电池优化？”确认框（ensurePermissions，和 BlockA11ySetupPage 同款）。
 * - 底部“还有 %1$s 项条件未完成 / 使用条件已满足”是 BlockA11ySetupPage 的原话。
 * - 后台运行建议（允许自启动、在「最近任务」锁定）是 BlockA11ySetupPage 的可选段，原样搬过来。
 * - vivo 那行是参考图里的原话。
 * 只作首页入口（权限没齐时显示），GKD 没有首次打开强制引导流程，这里也不做。
 */
@Composable
fun PermissionSetupPage() {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    val scope = rememberCoroutineScope()
    val platform = dashboardPlatformState()
    RefreshPermissions()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val listenerEnabled = notificationListenerEnabled()
    val batteryUnrestricted = ignoresBatteryOptimizations() == true
    // 和首页权限状态卡同款规则：主无障碍服务只在工作模式选了“无障碍”时才要求。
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
                windowInsets =
                    LocalHomeNavigationInsets.current ?: BottomAppBarDefaults.windowInsets,
            ) {
                Text(
                    text =
                        if (remaining == 0)
                            stringResource(Res.string.partial_disable_ready)
                        else
                            stringResource(
                                Res.string.partial_disable_remaining,
                                remaining.toString(),
                            ),
                    modifier = Modifier.weight(1f).padding(horizontal = itemHorizontalPadding),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) { contentPadding ->
        val isDark = LocalDarkTheme.current
        Column(
            Modifier.fillMaxSize()
                .then(if (isDark) Modifier else Modifier.lightGlassBackdrop())
                .padding(contentPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = itemHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(itemHorizontalPadding / 2),
        ) {
            Text(
                text = stringResource(Res.string.setup_permissions_subtitle),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
            LinearProgressIndicator(
                progress = { (total - remaining) / total.toFloat() },
                modifier = Modifier.fillMaxWidth(),
            )
            if (a11yRequired) {
                SetupStepCard(
                    step = 1,
                    imageVector = GkIcons.Memory,
                    title = stringResource(Res.string.a11y_service_label),
                    descriptionLines =
                        listOf(
                            stringResource(Res.string.a11y_permission_grant),
                            stringResource(Res.string.a11y_permission_regrant_description),
                        ),
                    satisfied = platform.a11yEnabled,
                    onEnable = ::openA11ySettings,
                )
            }
            SetupStepCard(
                step = if (a11yRequired) 2 else 1,
                imageVector = GkIcons.Notifications,
                title = stringResource(Res.string.notification_listener_label),
                descriptionLines =
                    listOf(stringResource(Res.string.voice_notify_status_disabled)),
                satisfied = listenerEnabled,
                onEnable = {
                    if (
                        host.openNotificationListenerSettings() == PlatformResult.Unsupported
                    ) {
                        ToastUtils.show(Res.string.platform_action_unsupported.getSync())
                    }
                },
            )
            SetupStepCard(
                step = if (a11yRequired) 3 else 2,
                imageVector = GkIcons.Bolt,
                title = stringResource(Res.string.battery_unrestricted_label),
                descriptionLines =
                    listOf(
                        stringResource(
                            Res.string.permission_ignore_battery_optimization_description,
                        ),
                        stringResource(Res.string.battery_optimization_dashboard_notice),
                    ),
                satisfied = batteryUnrestricted,
                onEnable =
                    mainVm.scope.launchUiAction {
                        mainVm.permissions.ensurePermissions(
                            AppPermission.IgnoreBatteryOptimizations,
                        )
                    },
            )
            Row(
                modifier = Modifier.padding(top = 28.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(Res.string.partial_disable_background_suggestions),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(Res.string.optional_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = homeCardColors,
                border = homeCardBorder,
            ) {
                Column(Modifier.fillMaxWidth()) {
                    SetupSuggestionRow(
                        title = stringResource(Res.string.autostart_allow),
                        onClick =
                            scope.launchUiAction {
                                if (
                                    mainVm.dialogRequests.confirm(
                                        title = getString(Res.string.autostart_allow),
                                        text = getString(Res.string.autostart_manual_description),
                                        confirmText = getString(Res.string.settings_go_to),
                                        dismissText = getString(Res.string.action_cancel),
                                        dismissOnRequest = true,
                                    )
                                ) {
                                    openAppDetails()
                                }
                            },
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    SetupSuggestionRow(
                        title = stringResource(Res.string.recents_lock),
                        onClick =
                            scope.launchUiAction {
                                if (
                                    mainVm.dialogRequests.confirm(
                                        title = getString(Res.string.recents_lock),
                                        text =
                                            getString(
                                                Res.string.recents_lock_manual_description,
                                            ),
                                        confirmText = getString(Res.string.settings_go_to),
                                        dismissText = getString(Res.string.action_cancel),
                                        dismissOnRequest = true,
                                    )
                                ) {
                                    openRecents()
                                }
                            },
                    )
                }
            }
            Text(
                text = stringResource(Res.string.vivo_autostart_tip),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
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
    descriptionLines: List<String>,
    satisfied: Boolean,
    onEnable: () -> Unit,
) {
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
                                .background(Color(0xFF22C55E))
                                .padding(8.dp)
                                .size(24.dp),
                        tint = Color.White,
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
                    if (satisfied) {
                        Text(
                            text = stringResource(Res.string.permission_done),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        descriptionLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (!satisfied) {
                Button(
                    onClick = onEnable,
                    modifier = Modifier.fillMaxWidth(),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color.Black,
                        ),
                    border = BorderStroke(1.dp, Color.Black.copy(alpha = 0.12f)),
                ) {
                    Text(text = stringResource(Res.string.go_enable))
                }
            }
        }
    }
}

@Composable
private fun SetupSuggestionRow(
    title: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(Res.string.permission_open_settings),
                    onClick = onClick,
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
        GkIcon(
            imageVector = GkIcons.OpenInNew,
            modifier = Modifier.size(24.dp),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}
