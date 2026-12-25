package li.gkd.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.model.findOption
import li.gkd.app.platform.requestAutomatorRestart
import li.gkd.app.resources.*
import li.gkd.app.settings.AutomatorMode
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.GkWorkModeCards
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.home.DashboardPrivilegeStatus
import li.gkd.app.ui.home.dashboardPlatformState
import li.gkd.app.ui.icon.GkPrivilegeConnectionIcon
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.platform.RefreshPermissions
import li.gkd.app.ui.platform.setPrivilegedA11yEnabled
import org.jetbrains.compose.resources.stringResource

/**
 * 工作模式页：特权服务入口在两张卡下面（蓝灰渐变文字）；两张卡只在工作模式页用。
 */
@Composable
fun WorkModePage() {
    val mainVm = MainViewModel.requireCurrent()
    RefreshPermissions()
    val platform = dashboardPlatformState()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val automatorMode: AutomatorMode = AutomatorMode.entries.findOption(store.automatorMode)

    // Selecting a mode only writes the setting; the service handover
    // used to wait for the next lifecycle sync with no feedback, so the
    // selected card and the running service disagreed in silence.
    // Kick the handover off right away and show the transition until
    // the selected mode's service is actually running.
    var previousMode by remember { mutableStateOf<AutomatorMode?>(null) }
    var showSwitching by remember { mutableStateOf(false) }
    LaunchedEffect(automatorMode) {
        val previous = previousMode
        previousMode = automatorMode
        if (previous != null && previous != automatorMode) {
            showSwitching = true
            requestAutomatorRestart()
            // Bounded: a service that cannot start (no permission, no
            // privilege connection) must not leave a permanent
            // "switching" line behind.
            kotlinx.coroutines.delay(15_000)
            showSwitching = false
        }
    }
    val selectedServiceRunning =
        when (automatorMode) {
            AutomatorMode.A11y -> platform.a11yRunning
            AutomatorMode.Automation -> platform.automationRunning
        }
    val switching = showSwitching && store.enableAutomator && !selectedServiceRunning

    val onPrivilege: () -> Unit = { mainVm.navigator.navigate(PrivilegeServiceRoute) }

    val privilegeConnected = platform.privilegeStatus == DashboardPrivilegeStatus.Connected
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    GkScaffold(
        modifier = Modifier.gkTopAppBarScroll(scrollBehavior),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    GkIconButton(
                        imageVector = GkIcons.ArrowBack,
                        onClick = mainVm.navigator::pop,
                    )
                },
                title = {
                    Text(text = stringResource(Res.string.work_mode_title))
                },
            )
        },
    ) { contentPadding ->
        Column(
            modifier =
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(contentPadding),
        ) {
            GkWorkModeCards(
                platform = platform,
                automatorMode = automatorMode,
            )
            if (switching) {
                Text(
                    text =
                        stringResource(
                            Res.string.log_work_mode_switching,
                            stringResource(automatorMode.labelResource),
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            // 特权服务入口挪到两张卡下面：小火箭 + 蓝灰渐变文字，居中，点进特权服务页。
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(top = 4.dp)
                        .clickable(onClick = onPrivilege)
                        .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GkPrivilegeConnectionIcon(
                    connected = privilegeConnected,
                    contentDescription =
                        stringResource(platform.privilegeStatus.labelResource),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(Res.string.work_mode_privilege_entry),
                    style =
                        MaterialTheme.typography.titleMedium.copy(
                            brush =
                                Brush.linearGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.primary,
                                        MaterialTheme.colorScheme.secondary,
                                    ),
                                ),
                        ),
                )
            }
            // 触摸优化手动开关：没手动选过（null）的老用户保持正在运行的版本，
            // 开关按实际在跑的版本显示，不再一律显示关。自动化模式不用无障碍，
            // 开关在该模式下禁用并说明，免得点了没任何效果。
            val touchOptimizationChecked =
                when (store.enablePrivilegedA11y) {
                    true -> true
                    false -> false
                    null -> platform.privilegedA11yRunning
                }
            val touchOptimizationEnabled = automatorMode == AutomatorMode.A11y
            Row(
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(Res.string.work_mode_privileged_optimization),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text =
                            stringResource(
                                if (touchOptimizationEnabled) {
                                    Res.string.work_mode_touch_optimization_desc
                                } else {
                                    Res.string.log_touch_optimization_automation_desc
                                },
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                GkSwitch(
                    checked = touchOptimizationChecked,
                    enabled = touchOptimizationEnabled,
                    onCheckedChange = { setPrivilegedA11yEnabled(it) },
                )
            }
            GkPageBottomSpace()
        }
    }
}
