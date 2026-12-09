package li.gkd.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import li.gkd.app.resources.*
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkGlassBackground
import li.gkd.app.ui.component.GkGlassCard
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkPageBottomSpace
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.gkTopAppBarScroll
import li.gkd.app.ui.component.rememberColumnScrollState
import li.gkd.app.ui.navigation.ActionLogRoute
import li.gkd.app.ui.navigation.ActivityLogRoute
import li.gkd.app.ui.navigation.AppListRoute
import li.gkd.app.ui.navigation.NotifReaderRoute
import li.gkd.app.ui.navigation.OnboardingRoute
import li.gkd.app.ui.navigation.SettingsRoute
import li.gkd.app.ui.navigation.SubsManageRoute
import li.gkd.app.ui.platform.LocalUiHost
import li.gkd.app.ui.platform.setStatusServiceEnabled
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import org.jetbrains.compose.resources.stringResource

/**
 * 功能页（v2）：首页只留跳广告和通知朗读，订阅/规则/日志/设置都藏到这里。
 * 每行点进去是原来的页面（单独路由 + 新的 HomeViewModel，引擎一字没动）。
 */
@Composable
fun featuresPage(
    vm: HomeViewModel,
): ScaffoldExt {
    val host = LocalUiHost.current
    val mainVm = MainViewModel.requireCurrent()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val platform = dashboardPlatformState()
    val scroll = rememberColumnScrollState()
    ResetPageScrollOnRequest(vm.homeState, BottomNavItem.Features, scroll::resetScrollAndAwait)
    return ScaffoldExt(
        BottomNavItem.Features,
        modifier = Modifier.gkTopAppBarScroll(scroll.scrollBehavior),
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
                PageItemCard(
                    GkIcons.StackedDocuments,
                    stringResource(Res.string.subscription_title),
                    stringResource(Res.string.features_subs_desc),
                    stringResource(Res.string.subscription_title),
                    { mainVm.navigator.navigate(SubsManageRoute) },
                )
                PageItemCard(
                    GkIcons.Android,
                    stringResource(Res.string.apps_title),
                    stringResource(Res.string.features_apps_desc),
                    stringResource(Res.string.apps_title),
                    { mainVm.navigator.navigate(AppListRoute) },
                )
                PageItemCard(
                    GkIcons.Notifications,
                    stringResource(Res.string.notif_reader_title),
                    stringResource(Res.string.features_notif_desc),
                    stringResource(Res.string.notif_reader_title),
                    { mainVm.navigator.navigate(NotifReaderRoute) },
                )
                PageItemCard(
                    GkIcons.History,
                    stringResource(Res.string.action_log_title),
                    stringResource(Res.string.action_log_description),
                    stringResource(Res.string.action_log_title),
                    { mainVm.navigator.navigate(ActionLogRoute()) },
                )
                if (platform.activityRunning) {
                    PageItemCard(
                        GkIcons.Layers,
                        stringResource(Res.string.activity_log_title),
                        stringResource(Res.string.activity_record_description),
                        stringResource(Res.string.activity_log_title),
                        { mainVm.navigator.navigate(ActivityLogRoute) },
                    )
                }
                PageSwitchItemCard(
                    GkIcons.Notifications,
                    stringResource(Res.string.persistent_notification),
                    stringResource(Res.string.status_statistics_description),
                    platform.statusRunning && store.enableStatusService,
                    host::setStatusServiceEnabled,
                )
                PageItemCard(
                    GkIcons.VerifiedUser,
                    stringResource(Res.string.onboarding_title),
                    stringResource(Res.string.onboarding_intro),
                    stringResource(Res.string.onboarding_title),
                    { mainVm.navigator.navigate(OnboardingRoute) },
                )
                PageItemCard(
                    GkIcons.Settings,
                    stringResource(Res.string.settings_title),
                    stringResource(Res.string.features_settings_desc),
                    stringResource(Res.string.settings_title),
                    { mainVm.navigator.navigate(SettingsRoute) },
                )
                GkPageBottomSpace()
            }
        }
    }
}

/** 订阅管理独立路由：复用原来的订阅页，带返回按钮。 */
@Composable
fun SubsManageRoutePage() {
    val mainVm = MainViewModel.requireCurrent()
    val vm = viewModel { HomeViewModel() }
    val state = vm.subscriptionsState.collectAsStateWithLifecycle()
    val page = subsManagePage(vm, state.value, onNavigateBack = mainVm.navigator::pop)
    GkScaffold(
        modifier = page.modifier,
        topBar = page.topBar,
        content = page.content,
    )
}

/** 应用列表独立路由：复用原来的应用页，带返回按钮。 */
@Composable
fun AppListRoutePage() {
    val mainVm = MainViewModel.requireCurrent()
    val vm = viewModel { HomeViewModel() }
    val state = vm.appsState.collectAsStateWithLifecycle()
    val page = appListPage(vm, state.value, onNavigateBack = mainVm.navigator::pop)
    GkScaffold(
        modifier = page.modifier,
        topBar = page.topBar,
        content = page.content,
    )
}

/** 设置独立路由：复用原来的设置页，带返回按钮。 */
@Composable
fun SettingsRoutePage() {
    val mainVm = MainViewModel.requireCurrent()
    val vm = viewModel { HomeViewModel() }
    val page = settingsPage(vm, onNavigateBack = mainVm.navigator::pop)
    GkScaffold(
        modifier = page.modifier,
        topBar = page.topBar,
        content = page.content,
    )
}

@Composable
private fun PageItemCard(
    imageVector: ImageVector,
    title: String,
    subtitle: String,
    onClickLabel: String,
    onClick: () -> Unit,
) {
    GkGlassCard(
        modifier =
            Modifier.semantics {
                onClick(label = onClickLabel, action = null)
            },
        onClick = onClick,
        contentPadding = PaddingValues(0.dp),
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
private fun PageSwitchItemCard(
    imageVector: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val onClick = { onCheckedChange(!checked) }
    val toggleLabel = stringResource(Res.string.item_toggle_description, title)
    GkGlassCard(
        modifier =
            Modifier.semantics(mergeDescendants = true) {
                onClick(label = toggleLabel, action = null)
            },
        onClick = onClick,
        contentPadding = PaddingValues(0.dp),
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
            Spacer(Modifier.width(8.dp))
            GkSwitch(
                checked = checked,
                onCheckedChange = null,
            )
        }
    }
}

@Composable
private fun IconTextCard(
    imageVector: ImageVector,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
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
