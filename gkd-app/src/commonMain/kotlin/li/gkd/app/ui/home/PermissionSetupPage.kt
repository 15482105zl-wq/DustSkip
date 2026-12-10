package li.gkd.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.model.findOption
import li.gkd.app.permission.AppPermission
import li.gkd.app.platform.PlatformResult
import li.gkd.app.resources.*
import li.gkd.app.settings.AutomatorMode
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkExpandableSection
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
import li.gkd.app.ui.platform.openNotificationListenerSettings
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.share.launchUiAction
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.util.ToastUtils
import org.jetbrains.compose.resources.stringResource

/**
 * 引导页“开启 N 项权限”：三步文案按简化方案草稿 v1（DustanSkip 自写，不照 GKD / VoiceNotify 原版）：
 * - 每步一句话为什么要 + “去开启”主按钮 + 默认折叠的“怎么开？”和“出问题怎么办”
 * - 无障碍那步只在工作模式选了“无障碍”时显示：选了“自动化”时点击滑动走特权服务，
 *   不需要开主无障碍服务，系统还会自动把它关掉，所以那步不显示、计数与标题都按 2 项算
 * - 第 1、2 步的“出问题怎么办”都是“受限设置”那三步；第 3 步写电池通用说法，不写品牌专属行
 * - 首次打开且权限没齐时由 AppOverlayHost 直接进本页（见 setupGuideAutoShown），底部留“稍后再说”
 * - 底部“还有 %1$s 项条件未完成 / 使用条件已满足”是 BlockA11ySetupPage 的原话，保留
 */
@Composable
fun PermissionSetupPage() {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    val platform = dashboardPlatformState()
    RefreshPermissions()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val listenerEnabled = notificationListenerEnabled()
    val batteryUnrestricted = ignoresBatteryOptimizations() == true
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
                TextButton(onClick = mainVm.navigator::pop) {
                    Text(text = stringResource(Res.string.setup_later))
                }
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
            Text(
                text = stringResource(Res.string.setup_guide_notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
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
                    description = stringResource(Res.string.setup_a11y_why),
                    satisfied = platform.a11yEnabled,
                    onEnable = ::openA11ySettings,
                    howTo = stringResource(Res.string.setup_a11y_how),
                    trouble = stringResource(Res.string.setup_restricted_help),
                )
            }
            SetupStepCard(
                step = if (a11yRequired) 2 else 1,
                imageVector = GkIcons.Notifications,
                title = stringResource(Res.string.notification_listener_label),
                description = stringResource(Res.string.setup_listener_why),
                satisfied = listenerEnabled,
                onEnable = {
                    if (
                        host.openNotificationListenerSettings() == PlatformResult.Unsupported
                    ) {
                        ToastUtils.show(Res.string.platform_action_unsupported.getSync())
                    }
                },
                howTo = stringResource(Res.string.setup_listener_how),
                trouble = stringResource(Res.string.setup_restricted_help),
            )
            SetupStepCard(
                step = if (a11yRequired) 3 else 2,
                imageVector = GkIcons.Bolt,
                title = stringResource(Res.string.battery_unrestricted_label),
                description = stringResource(Res.string.setup_battery_why),
                satisfied = batteryUnrestricted,
                onEnable =
                    mainVm.scope.launchUiAction {
                        mainVm.permissions.ensurePermissions(
                            AppPermission.IgnoreBatteryOptimizations,
                        )
                    },
                howTo = stringResource(Res.string.setup_battery_how),
                trouble = stringResource(Res.string.setup_battery_trouble),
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
    satisfied: Boolean,
    onEnable: () -> Unit,
    howTo: String,
    trouble: String,
) {
    var howExpanded by remember { mutableStateOf(false) }
    var troubleExpanded by remember { mutableStateOf(false) }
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
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
                GkExpandableSection(
                    expanded = howExpanded,
                    onToggle = { howExpanded = !howExpanded },
                    header = { indicator ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(Res.string.setup_how_to),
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
                GkExpandableSection(
                    expanded = troubleExpanded,
                    onToggle = { troubleExpanded = !troubleExpanded },
                    header = { indicator ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(Res.string.setup_trouble),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            indicator()
                        }
                    },
                ) {
                    Text(
                        text = trouble,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}
