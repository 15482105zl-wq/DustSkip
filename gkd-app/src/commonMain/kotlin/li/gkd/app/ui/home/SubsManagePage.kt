package li.gkd.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import li.gkd.app.app.AppSort
import li.gkd.app.error.messageResource
import li.gkd.app.model.findOption
import li.gkd.app.network.AppLinks
import li.gkd.app.resources.*
import li.gkd.app.rule.RuleConfigIndex
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.state.Loadable
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkAppBarTextField
import li.gkd.app.ui.component.GkAppNameText
import li.gkd.app.ui.component.GkEmptyState
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkLoadingState
import li.gkd.app.ui.component.GkSettingItem
import li.gkd.app.ui.component.GkSubsAppCard
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkPageBottomSpace
import li.gkd.app.ui.component.rememberPinnedListScrollState
import li.gkd.app.ui.component.rememberRuleControlEnvironment
import li.gkd.app.ui.image.GkAppIcon
import li.gkd.app.ui.navigation.SubsAppGroupListRoute
import li.gkd.app.ui.navigation.SubsAppListRoute
import li.gkd.app.ui.navigation.SubsCategoryRoute
import li.gkd.app.ui.navigation.SubsGlobalGroupListRoute
import li.gkd.app.ui.share.launchUi
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.ui.subscription.SubsAppListViewModel
import li.gkd.app.ui.subscription.SubsManageUiState
import li.gkd.app.ui.subscription.filterSubsApps
import li.gkd.app.util.ToastUtils
import li.gkd.db.SubscriptionIds
import org.jetbrains.compose.resources.stringResource

/**
 * 跳广告页：只留订阅规则 667 的版本、更新时间、立即更新，按应用搜索和开关。
 * 添加订阅、规则类别、全局规则、本地订阅、配置教程收进底部的“高级”。订阅列表、多选删除、
 * 拖拽排序、匹配开关这些入口都拿掉了，只留内置订阅本身。
 */
@Composable
fun subsManagePage(
    vm: HomeViewModel,
    loadableState: Loadable<SubsManageUiState>,
): ScaffoldExt {
    val mainVm = MainViewModel.requireCurrent()
    val state = loadableState.value
    val subItems = state?.subItems.orEmpty()
    val subsIdToRaw = state?.subscriptions.orEmpty()
    val sub667 = subItems.firstOrNull { it.id == 667L }
    val raw667 = subsIdToRaw[667L]

    val refresh: () -> Unit = {
        vm.scope.launchUi { vm.refreshSubscriptions().message()?.let { ToastUtils.show(it) } }
    }
    val refreshing by SubscriptionRepository.updating.collectAsStateWithLifecycle()

    val appListVm = viewModel { SubsAppListViewModel(SubsAppListRoute(667L)) }
    val scope = appListVm.scope
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val appListState by appListVm.uiState.collectAsStateWithLifecycle()
    val environment = rememberRuleControlEnvironment()
    val appInfoMap = environment.apps
    val visits = rememberVisitOrder()
    val searchStr by appListVm.searchStr.collectAsStateWithLifecycle()
    val appState = appListState.value
    val configIndex = remember(appState?.configs) { appState?.configs?.let(::RuleConfigIndex) }
    val sortedApps =
        remember(appState, environment, store, visits) {
            filterSubsApps(
                appState?.subscription?.apps.orEmpty(),
                environment.apps,
                store,
                appState?.appActionOrder.orEmpty(),
                visits.value.orEmpty(),
                environment.blockedApps,
                { it.subsAppGroupType },
                { AppSort.options.findOption(it.subsAppSort) },
                { it.subsAppShowBlock },
                triggerCounts = appState?.triggerStats?.byApp.orEmpty().mapValues { it.value.count },
            )
        }
    val apps =
        remember(sortedApps, searchStr, appInfoMap) {
            sortedApps.filter { app ->
                app.id.contains(searchStr, true) ||
                    (appInfoMap[app.id]?.name ?: app.name).orEmpty().contains(searchStr, true)
            }
        }
    var advancedExpanded by remember { mutableStateOf(false) }

    val pageScrollState = rememberPinnedListScrollState()
    val scrollBehavior = pageScrollState.scrollBehavior
    val lazyListState = pageScrollState.listState
    ResetPageScrollOnRequest(
        vm.homeState,
        BottomNavItem.SkipAds,
        pageScrollState::resetScrollAndAwait,
    )
    return ScaffoldExt(
        navItem = BottomNavItem.SkipAds,
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scrollBehavior,
                title = { Text(text = BottomNavItem.SkipAds.label) },
            )
        },
    ) { contentPadding ->
        LazyColumn(
            state = lazyListState,
            modifier = Modifier.padding(contentPadding).fillMaxSize(),
        ) {
            if (loadableState is Loadable.Failure) {
                item("load-error") {
                    Text(
                        text = loadableState.cause.messageResource(),
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (sub667 != null && raw667 != null) {
                item("subs-header") {
                    Card(
                        modifier =
                            Modifier.fillMaxWidth()
                                .padding(
                                    horizontal = itemHorizontalPadding,
                                    vertical = itemVerticalPadding,
                                ),
                        shape = MaterialTheme.shapes.large,
                        colors = homeCardColors,
                        border = homeCardBorder,
                    ) {
                        Row(
                            modifier =
                                Modifier.fillMaxWidth().padding(itemVerticalPadding),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(Res.string.subs_rule_667),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text =
                                        stringResource(
                                            Res.string.subs_version_update,
                                            stringResource(
                                                Res.string.version_prefixed,
                                                raw667.version.toString(),
                                            ),
                                            subsUpdateText(sub667.mtime),
                                        ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = refresh,
                                enabled = !refreshing,
                            ) {
                                Text(text = stringResource(Res.string.subs_update_now))
                            }
                        }
                    }
                }
            }
            item("app-search") {
                Card(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(
                                horizontal = itemHorizontalPadding,
                                vertical = itemVerticalPadding,
                            ),
                    shape = MaterialTheme.shapes.large,
                    colors = homeCardColors,
                    border = homeCardBorder,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(itemVerticalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GkIcon(
                            imageVector = Icons.Filled.Search,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        GkAppBarTextField(
                            value = searchStr,
                            onValueChange = appListVm::setSearchStr,
                            hint = stringResource(Res.string.app_search_hint),
                            modifier = Modifier.weight(1f),
                        )
                        if (searchStr.isNotEmpty()) {
                            GkIconButton(
                                imageVector = GkIcons.Close,
                                onClick = { appListVm.setSearchStr("") },
                            )
                        }
                    }
                }
            }
            if (appListState is Loadable.Loading) {
                item("apps-loading") { GkLoadingState() }
            }
            if (appState != null && configIndex != null) {
                items(apps, { it.id }) { app ->
                    val enabledGroupCount =
                        remember(app, appState, environment) {
                            app.groups.count { group ->
                                environment
                                    .resolve(
                                        appState.subscription,
                                        group,
                                        app.id,
                                        appState.configs,
                                        configIndex,
                                    )
                                    .configuredEnabled
                            }
                        }
                    GkSubsAppCard(
                        appIcon = { GkAppIcon(app.id, 32.dp) },
                        appName = { GkAppNameText(app.id, app.name) },
                        subsId = 667L,
                        rawApp = app,
                        enabledGroupCount = enabledGroupCount,
                        triggerSummary = appState.triggerStats?.app(app.id),
                        appInfo = appInfoMap[app.id],
                        control =
                            environment.app(
                                667L,
                                app.id,
                                appState.configs,
                                configIndex,
                            ),
                        onClick = {
                            mainVm.navigator.navigate(SubsAppGroupListRoute(667L, app.id))
                        },
                        onSettingChange = { setting ->
                            val request =
                                appListVm.prepareSwitches(appState, setOf(app.id))
                            scope.launchUi {
                                appListVm.applySwitches(request, setting).failureMessage()?.let {
                                    ToastUtils.show(it)
                                }
                            }
                        },
                    )
                }
            }
            if (apps.isEmpty() && appListState !is Loadable.Loading) {
                item("apps-empty") {
                    GkEmptyState(
                        text =
                            if (searchStr.isNotEmpty())
                                stringResource(Res.string.search_no_results)
                            else stringResource(Res.string.rules_empty),
                    )
                }
            }
            item("advanced") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    GkSettingItem(
                        title = stringResource(Res.string.advanced_settings),
                        imageVector =
                            if (advancedExpanded) GkIcons.ExpandLess
                            else GkIcons.ExpandMore,
                        onClick = { advancedExpanded = !advancedExpanded },
                    )
                    AnimatedVisibility(visible = advancedExpanded) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            GkSettingItem(
                                title = stringResource(Res.string.subscription_add),
                                onClick = {
                                    vm.scope.launchUi { mainVm.subsLinkDialog.request() }
                                },
                            )
                            GkSettingItem(
                                title = stringResource(Res.string.rule_categories),
                                onClick = {
                                    mainVm.navigator.navigate(SubsCategoryRoute(667L))
                                },
                            )
                            GkSettingItem(
                                title = stringResource(Res.string.global_rules),
                                onClick = {
                                    mainVm.navigator.navigate(SubsGlobalGroupListRoute(667L))
                                },
                            )
                            GkSettingItem(
                                title = stringResource(Res.string.subs_local),
                                onClick = {
                                    mainVm.navigator.navigate(
                                        SubsAppListRoute(SubscriptionIds.LOCAL),
                                    )
                                },
                            )
                            GkSettingItem(
                                title = stringResource(Res.string.config_tutorial),
                                onClick = {
                                    mainVm.navigator.openWebPage(AppLinks.SubscriptionHelp)
                                },
                            )
                        }
                    }
                }
            }
            gkPageBottomSpace()
        }
    }
}

/** 订阅规则 667 的更新时间：是今天就写“今天已更新”，否则写真实日期。 */
@Composable
private fun subsUpdateText(mtime: Long): String {
    val zone = ZoneId.systemDefault()
    val updateDate = Instant.ofEpochMilli(mtime).atZone(zone).toLocalDate()
    return if (updateDate == LocalDate.now(zone)) {
        stringResource(Res.string.subs_updated_today)
    } else {
        stringResource(
            Res.string.subs_rule_667_updated_on,
            updateDate.format(DateTimeFormatter.ISO_LOCAL_DATE),
        )
    }
}
