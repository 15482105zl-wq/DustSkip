package li.gkd.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import li.gkd.app.resources.*
import li.gkd.app.rule.RuleConfigIndex
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.settings.SubscriptionUpdateInterval
import li.gkd.app.state.Loadable
import li.gkd.app.subscription.RawSubscription
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.app.subscription.SubscriptionResult
import li.gkd.app.subscription.matchesSearch
import li.gkd.app.subscription.subsDisplayName
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkAlertDialog
import li.gkd.app.ui.component.GkAppBarTextField
import li.gkd.app.ui.component.GkAppFilterContent
import li.gkd.app.ui.component.GkAppNameText
import li.gkd.app.ui.component.GkEmptyState
import li.gkd.app.ui.component.GkFilterIconButton
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkLoadingState
import li.gkd.app.ui.component.GkMatchingBanner
import li.gkd.app.ui.component.GkSettingItem
import li.gkd.app.ui.component.GkSettingsDialog
import li.gkd.app.ui.component.GkSubscriptionActions
import li.gkd.app.ui.component.GkSubsAppCard
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTextMenu
import li.gkd.app.ui.component.GkTextSwitch
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkPageBottomSpace
import li.gkd.app.ui.component.rememberPinnedListScrollState
import li.gkd.app.ui.component.rememberReorderSession
import li.gkd.app.ui.component.rememberRuleControlEnvironment
import li.gkd.app.ui.image.GkAppIcon
import li.gkd.app.ui.navigation.SubsAppGroupListRoute
import li.gkd.app.ui.navigation.SubsAppListRoute
import li.gkd.app.ui.navigation.SubsCategoryRoute
import li.gkd.app.ui.navigation.SubsGlobalGroupListRoute
import li.gkd.app.ui.navigation.UpsertRuleGroupRoute
import li.gkd.app.ui.option.UpdateTimeOption
import li.gkd.app.ui.share.launchUi
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.ui.subscription.SubsAppListViewModel
import li.gkd.app.ui.subscription.SubsManageUiState
import li.gkd.app.ui.subscription.filterSubsApps
import li.gkd.app.util.ToastUtils
import li.gkd.db.SubsItem
import li.gkd.db.SubscriptionIds
import org.jetbrains.compose.resources.stringResource
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.longPressDraggableHandle
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * 跳广告页：订阅行（每个订阅一行：名字、版本和更新时间、小的立即更新、使用开关、编辑、删除，长按可拖拽排序），更新频率行，高级（添加订阅 / 规则类别 / 全局规则 / 本地订阅 /
 * 配置教程），搜索框，开着那个订阅的应用列表。多选删除没恢复，订阅只能逐个删；
 * 下面列表显示开着的那个远程订阅，没有开着的就显示空态；点订阅行打开它的详情。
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
    val loadErrors = state?.loadErrors.orEmpty()
    val refreshErrors = state?.refreshErrors.orEmpty()
    val remoteItems = remember(subItems) { subItems.filter { !it.isLocal } }
    // 原码逻辑：没有单独的选中状态，下面列表显示开着的那个远程订阅。
    val enabledItem = remoteItems.firstOrNull { it.enable }
    val enabledId = enabledItem?.id

    val refreshing by SubscriptionRepository.updating.collectAsStateWithLifecycle()
    val powerWarningItem by vm.powerWarningItemFlow.collectAsStateWithLifecycle()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val settingsDialogVisible by vm.settingsDialogVisible.collectAsStateWithLifecycle()

    if (settingsDialogVisible) {
        GkSettingsDialog(
            onDismissRequest = { vm.setSettingsDialogVisible(false) },
            title = stringResource(Res.string.subscription_settings),
        ) {
            GkTextMenu(
                title = stringResource(Res.string.subscriptions_update),
                option = UpdateTimeOption.objects.findOption(store.updateSubsInterval),
                onOptionChange = { vm.setUpdateInterval(it.value) },
            )
            GkTextSwitch(
                title = stringResource(Res.string.subscription_battery_warning),
                subtitle = stringResource(Res.string.subscription_battery_warning_setting),
                checked = store.subsPowerWarn,
                onCheckedChange = vm::setPowerWarningEnabled,
            )
        }
    }

    val refreshSub: (Long) -> Unit = { id ->
        vm.scope.launchUi { vm.refreshSubscription(id).message()?.let { ToastUtils.show(it) } }
    }
    val toggleUse: (SubsItem, Boolean) -> Unit = { item, enabled ->
        vm.scope.launchUi { vm.requestSubscriptionEnabled(item, enabled) }
    }
    val deleteSub: (SubsItem) -> Unit = { item ->
        vm.scope.launchUi {
            val confirmed =
                mainVm.dialogRequests.confirm(
                    Res.string.subscription_delete.getSync(),
                    Res.string.subscriptions_delete_confirmation.getSync(1),
                    error = true,
                )
            if (!confirmed) return@launchUi
            val result = vm.deleteSubscriptions(setOf(item.id))
            if (result is SubscriptionResult.Success) {
                ToastUtils.show(
                    if (result.count > 0)
                        Res.string.subscriptions_deleted_count.getSync(result.count)
                    else Res.string.selected_subscriptions_changed.getSync(),
                )
            } else {
                result.message()?.let { ToastUtils.show(it) }
            }
        }
    }

    val editSub: (SubsItem) -> Unit = { item ->
        item.updateUrl?.let { currentUrl ->
            vm.scope.launchUi {
                val newUrl = mainVm.subsLinkDialog.request(currentUrl) ?: return@launchUi
                val result = SubscriptionRepository.addOrModifyRemote(newUrl, item.id)
                if (result is SubscriptionResult.Success) {
                    // 链接改完再重新下载校验；失败时行里本来就有红色内联报错，这里再弹 Toast。
                    vm.refreshSubscription(item.id).message()?.let { ToastUtils.show(it) }
                } else {
                    result.message()?.let { ToastUtils.show(it) }
                }
            }
        }
    }

    // 耗电提醒（上游原有的）：一次只能开一个，开之前先把其余的关掉，
    // 所以一般不再出现；万一出现了，确认了才真的启用。
    powerWarningItem?.let { item ->
        GkAlertDialog(
            title = { Text(text = stringResource(Res.string.subscription_battery_warning)) },
            text = {
                Column {
                    Text(text = stringResource(Res.string.subscription_multiple_enabled_warning))
                    Text(text = stringResource(Res.string.subscription_battery_help))
                }
            },
            onDismissRequest = {},
            confirmButton = {
                TextButton(
                    onClick = { vm.scope.launchUi { vm.confirmPowerWarning() } },
                    colors =
                        ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                ) {
                    Text(text = stringResource(Res.string.enable_anyway))
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissPowerWarning) {
                    Text(text = stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    val appListVm =
        viewModel(key = "subs-app-list-$enabledId") {
            SubsAppListViewModel(SubsAppListRoute(enabledId ?: 667L))
        }
    val scope = appListVm.scope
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
        remember(sortedApps, searchStr, appInfoMap, appState) {
            sortedApps.filter { app ->
                app.matchesSearch(
                    searchStr,
                    (appInfoMap[app.id]?.name ?: app.name).orEmpty(),
                    appState?.subscription,
                )
            }
        }
    var advancedExpanded by remember { mutableStateOf(false) }
    var frequencyExpanded by remember { mutableStateOf(false) }
    var filterExpanded by remember { mutableStateOf(false) }
    // 订阅行支持长按拖拽排序：拖动时直接改本地顺序，松手后把新顺序写库；
    // 只在远程订阅之间重排，本地订阅的顺序不受影响。
    val reorderSession = rememberReorderSession(remoteItems) { it.id }
    val canDragSubs = remoteItems.size > 1

    val pageScrollState = rememberPinnedListScrollState()
    val scrollBehavior = pageScrollState.scrollBehavior
    val lazyListState = pageScrollState.listState
    val reorderableState =
        rememberReorderableLazyListState(lazyListState) { from, to ->
            val fromIndex = reorderSession.items.indexOfFirst { it.id == from.key }
            val toIndex = reorderSession.items.indexOfFirst { it.id == to.key }
            reorderSession.move(fromIndex, toIndex)
        }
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
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                title = { Text(text = BottomNavItem.SkipAds.label) },
                actions = {
                    GkSubscriptionActions(
                        matching = store.enableMatch,
                        onToggleMatching = vm::toggleMatching,
                        onSettings = { vm.setSettingsDialogVisible(true) },
                        onMenuOpen = {
                            if (refreshing)
                                ToastUtils.show(Res.string.subscription_refresh_wait.getSync())
                            !refreshing
                        },
                        onAddAppRule = {
                            mainVm.navigator.navigate(
                                UpsertRuleGroupRoute(
                                    subsId = SubscriptionIds.LOCAL,
                                    groupKey = null,
                                    appId = "",
                                    forward = true,
                                ),
                            )
                        },
                        onAddGlobalRule = {
                            mainVm.navigator.navigate(
                                UpsertRuleGroupRoute(
                                    subsId = SubscriptionIds.LOCAL,
                                    groupKey = null,
                                    appId = null,
                                    forward = true,
                                ),
                            )
                        },
                    )
                },
            )
        },
    ) { contentPadding ->
        LazyColumn(
            state = lazyListState,
            modifier =
                Modifier.padding(contentPadding)
                    .fillMaxSize()
                    .then(Modifier.glassBackdrop()),
        ) {
            item("matching-banner") { GkMatchingBanner(store.enableMatch, vm::enableMatching) }
            if (loadableState is Loadable.Failure) {
                item("load-error") {
                    Text(
                        text = loadableState.cause.messageResource(),
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (loadableState is Loadable.Loading) {
                item("subs-loading") { GkLoadingState() }
            }
            if (loadableState is Loadable.Ready) {
                if (remoteItems.isEmpty()) {
                    item("subs-empty") {
                        GkEmptyState(
                            text = stringResource(Res.string.subs_empty),
                            action = {
                                Button(
                                    onClick = {
                                        vm.scope.launchUi {
                                            mainVm.subsLinkDialog.request()
                                        }
                                    },
                                ) {
                                    Text(text = stringResource(Res.string.subscription_add))
                                }
                            },
                        )
                    }
                } else {
                    reorderSession.items.forEach { item ->
                        item(item.id) {
                            val interactionSource = remember { MutableInteractionSource() }
                            ReorderableItem(
                                state = reorderableState,
                                key = item.id,
                                enabled = canDragSubs,
                            ) {
                                SubsRow(
                                    item = item,
                                    raw = subsIdToRaw[item.id],
                                    loadError = loadErrors[item.id],
                                    refreshError = refreshErrors[item.id],
                                    selected = item.id == enabledId,
                                    refreshing = refreshing,
                                    onSelect = { mainVm.subsSheet.show(item.id) },
                                    onRefresh = { refreshSub(item.id) },
                                    onToggleUse = { enabled -> toggleUse(item, enabled) },
                                    onDelete = { deleteSub(item) },
                                    onEdit = { editSub(item) },
                                    dragModifier =
                                        Modifier.longPressDraggableHandle(
                                            enabled = canDragSubs,
                                            interactionSource = interactionSource,
                                            onDragStarted = {
                                                reorderSession.startDragging()
                                            },
                                            onDragStopped = {
                                                val result = reorderSession.finishDragging()
                                                val reordered = result.reorderedItems
                                                if (
                                                    result.moved && reordered != null &&
                                                        reordered.size == remoteItems.size
                                                ) {
                                                    vm.scope.launchUi {
                                                        var saved = false
                                                        try {
                                                            // 只在远程订阅之间重排：原有的 order
                                                            // 值集合不变，按新顺序重新分配，
                                                            // 本地订阅的顺序不受影响。
                                                            val orders =
                                                                remoteItems.map { it.order }
                                                                    .sorted()
                                                            vm.updateOrder(
                                                                reordered.mapIndexed { index, reorderedItem ->
                                                                    reorderedItem.copy(
                                                                        order = orders[index],
                                                                    )
                                                                },
                                                            )
                                                            saved = true
                                                        } finally {
                                                            if (!saved) reorderSession.reset()
                                                        }
                                                    }
                                                } else if (result.moved) {
                                                    reorderSession.reset()
                                                }
                                            },
                                        ),
                                )
                            }
                        }
                    }
                }
                // 没有开着的订阅：空状态跟在订阅行后面、更新频率卡前面，
                // 不再沉在页面最底下；订阅存在但全关时文案与“没有任何订阅”区分开，
                // 并在这里直接给本地订阅入口。
                if (remoteItems.isNotEmpty() && enabledItem == null) {
                    item("subs-none-enabled") {
                        GkEmptyState(
                            text = stringResource(Res.string.subs_none_enabled),
                            action = {
                                Button(
                                    onClick = {
                                        mainVm.navigator.navigate(
                                            SubsAppListRoute(SubscriptionIds.LOCAL),
                                        )
                                    },
                                ) {
                                    Text(text = stringResource(Res.string.subs_local))
                                }
                            },
                        )
                    }
                }
            }
            item("update-frequency") {
                Card(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(horizontal = itemHorizontalPadding, vertical = 4.dp),
                    shape = MaterialTheme.shapes.large,
                    colors = homeCardColors,
                    border = homeCardBorder,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // 已存的旧值（比如删掉的每年）显示时回落到每天。
                        val effectiveInterval =
                            SubscriptionUpdateInterval.normalize(store.updateSubsInterval)
                        val currentInterval =
                            UpdateTimeOption.objects.findOption(effectiveInterval)
                        GkSettingItem(
                            title = stringResource(Res.string.update_frequency),
                            subtitle =
                                if (currentInterval == UpdateTimeOption.Pause) {
                                    stringResource(Res.string.update_auto_paused)
                                } else {
                                    stringResource(
                                        Res.string.update_auto_interval,
                                        stringResource(currentInterval.labelResource),
                                    )
                                },
                            imageVector =
                                if (frequencyExpanded) GkIcons.ExpandLess else GkIcons.ExpandMore,
                            onClick = { frequencyExpanded = !frequencyExpanded },
                        )
                        AnimatedVisibility(visible = frequencyExpanded) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                UpdateTimeOption.objects.forEach { option ->
                                    Row(
                                        modifier =
                                            Modifier.fillMaxWidth()
                                                .clickable {
                                                    vm.setUpdateInterval(option.value)
                                                    frequencyExpanded = false
                                                }
                                                .padding(
                                                    horizontal = itemHorizontalPadding,
                                                    vertical = 12.dp,
                                                ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(
                                            selected = option.value == effectiveInterval,
                                            onClick = null,
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text(
                                            text = stringResource(option.labelResource),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item("advanced") {
                Card(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(horizontal = itemHorizontalPadding, vertical = 4.dp),
                    shape = MaterialTheme.shapes.large,
                    colors = homeCardColors,
                    border = homeCardBorder,
                ) {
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
                                        vm.scope.launchUi {
                                            // 新加的订阅加完就是开着的，列表直接显示它，不用再选中。
                                            mainVm.subsLinkDialog.request()
                                        }
                                    },
                                )
                                if (enabledId != null) {
                                    GkSettingItem(
                                        title = stringResource(Res.string.rule_categories),
                                        onClick = {
                                            mainVm.navigator.navigate(SubsCategoryRoute(enabledId))
                                        },
                                    )
                                    GkSettingItem(
                                        title = stringResource(Res.string.global_rules),
                                        onClick = {
                                            mainVm.navigator.navigate(
                                                SubsGlobalGroupListRoute(enabledId),
                                            )
                                        },
                                    )
                                }
                                GkSettingItem(
                                    title = stringResource(Res.string.subs_local),
                                    onClick = {
                                        mainVm.navigator.navigate(
                                            SubsAppListRoute(SubscriptionIds.LOCAL),
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
            if (enabledItem != null) {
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
                            GkFilterIconButton(
                                filtered =
                                    sortedApps.size <
                                        appState?.subscription?.apps.orEmpty().size,
                                onClick = { filterExpanded = true },
                            )
                            Box(
                                modifier = Modifier.wrapContentSize(Alignment.TopStart),
                            ) {
                                DropdownMenu(
                                    expanded = filterExpanded,
                                    onDismissRequest = { filterExpanded = false },
                                ) {
                                    GkAppFilterContent(
                                        sort = store.subsAppSort,
                                        groupType = store.subsAppGroupType,
                                        showBlockApps = store.subsAppShowBlock,
                                        onSort = appListVm::setSortType,
                                        onAppGroup = appListVm::setAppGroupType,
                                        onToggleBlock = appListVm::toggleShowBlockApps,
                                    )
                                }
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
                        Box(
                            modifier = Modifier.padding(horizontal = itemHorizontalPadding),
                        ) {
                            GkSubsAppCard(
                                appIcon = { GkAppIcon(app.id, 32.dp) },
                                appName = { GkAppNameText(app.id, app.name) },
                                subsId = enabledItem.id,
                                rawApp = app,
                                enabledGroupCount = enabledGroupCount,
                                triggerSummary = appState.triggerStats?.app(app.id),
                                appInfo = appInfoMap[app.id],
                                control =
                                    environment.app(
                                        enabledItem.id,
                                        app.id,
                                        appState.configs,
                                        configIndex,
                                    ),
                                onClick = {
                                    mainVm.navigator.navigate(
                                        SubsAppGroupListRoute(enabledItem.id, app.id),
                                    )
                                },
                                onSettingChange = { setting ->
                                    val request =
                                        appListVm.prepareSwitches(appState, setOf(app.id))
                                    scope.launchUi {
                                        appListVm.applySwitches(request, setting)
                                            .failureMessage()
                                            ?.let { ToastUtils.show(it) }
                                    }
                                },
                            )
                        }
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
            }
            gkPageBottomSpace()
        }
    }
}

/** 一行一个订阅：名字、版本和更新时间、小的立即更新、使用开关、编辑；非内置的还有红色删除。长按卡片可拖拽排序。 */
@Composable
private fun SubsRow(
    item: SubsItem,
    raw: RawSubscription?,
    loadError: Exception?,
    refreshError: Exception?,
    selected: Boolean,
    refreshing: Boolean,
    onSelect: () -> Unit,
    onRefresh: () -> Unit,
    onToggleUse: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit,
    dragModifier: Modifier = Modifier,
) {
    Card(
        modifier =
            Modifier.fillMaxWidth()
                .padding(horizontal = itemHorizontalPadding, vertical = 4.dp)
                .then(dragModifier),
        shape = MaterialTheme.shapes.large,
        colors = homeCardColors,
        border =
            if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            else homeCardBorder,
        onClick = onSelect,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(itemVerticalPadding),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = subsDisplayName(item.id, raw),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(Res.string.subs_use),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(8.dp))
                // 开关本身只有 20dp 高，外面包一层 48dp 的点击区。
                Box(
                    modifier = Modifier.minimumInteractiveComponentSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    GkSwitch(
                        checked = item.enable,
                        onCheckedChange = onToggleUse,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (raw != null) {
                    Text(
                        text =
                            stringResource(
                                Res.string.subs_version_update,
                                stringResource(
                                    Res.string.version_prefixed,
                                    raw.version.toString(),
                                ),
                                subsUpdateText(item.mtime),
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Text(
                        text = (loadError ?: refreshError)?.messageResource().orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                }
                // 链接能改：667 也能改，后备链不动；没链接的订阅没有编辑入口。
                if (item.updateUrl != null) {
                    TextButton(
                        onClick = onEdit,
                        enabled = !refreshing,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Text(text = stringResource(Res.string.action_edit))
                    }
                }
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                    Text(
                        text = stringResource(Res.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (raw != null) {
                    TextButton(
                        onClick = onRefresh,
                        enabled = !refreshing,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Text(text = stringResource(Res.string.subs_update_now))
                    }
                }
            }
            if (raw != null && refreshError != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = refreshError.messageResource(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onRefresh,
                        enabled = !refreshing,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Text(text = stringResource(Res.string.action_retry))
                    }
                }
            }
            if (raw == null && loadError != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = onRefresh,
                        enabled = !refreshing,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Text(text = stringResource(Res.string.action_retry))
                    }
                }
            }
        }
    }
}

/** 订阅的更新时间：是今天就写“今天已更新”，否则写真实日期。不写死任何订阅号。 */
@Composable
fun subsUpdateText(mtime: Long): String {
    val zone = ZoneId.systemDefault()
    val updateDate = Instant.ofEpochMilli(mtime).atZone(zone).toLocalDate()
    return if (updateDate == LocalDate.now(zone)) {
        stringResource(Res.string.subs_updated_today)
    } else {
        stringResource(
            Res.string.subs_updated_on,
            updateDate.format(DateTimeFormatter.ISO_LOCAL_DATE),
        )
    }
}
