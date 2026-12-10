package li.gkd.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.gkd.app.model.findOption
import li.gkd.app.resources.*
import li.gkd.app.settings.AutomatorMode
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.GkWorkModeCards
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.home.DashboardPrivilegeStatus
import li.gkd.app.ui.home.dashboardPlatformState
import li.gkd.app.ui.icon.GkPrivilegeConnectionIcon
import li.gkd.app.ui.navigation.PrivilegeServiceRoute
import li.gkd.app.ui.platform.RefreshPermissions
import org.jetbrains.compose.resources.stringResource

/**
 * 工作模式页：顶栏右上角是特权服务入口；两张卡和首页共用 GkWorkModeCards，
 * 只是这里自动化卡里不放“前往特权服务页面”那一行。
 */
@Composable
fun WorkModePage() {
    val mainVm = MainViewModel.requireCurrent()
    RefreshPermissions()
    val platform = dashboardPlatformState()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val automatorMode: AutomatorMode = AutomatorMode.entries.findOption(store.automatorMode)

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
                actions = {
                    // 小火箭是特权服务入口：图标 +“特权服务”文字，光一个图标别人不知道是干嘛的。
                    TextButton(onClick = onPrivilege) {
                        GkPrivilegeConnectionIcon(
                            connected = privilegeConnected,
                            contentDescription =
                                stringResource(platform.privilegeStatus.labelResource),
                            tint =
                                if (
                                    platform.privilegeStatus ==
                                        DashboardPrivilegeStatus.DisconnectedDesired
                                )
                                    MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(text = stringResource(Res.string.privilege_service))
                    }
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
                showPrivilegeLink = false,
            )
            GkPageBottomSpace()
        }
    }
}
