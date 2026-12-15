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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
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
import li.gkd.app.settings.SubscriptionUpdateInterval
import li.gkd.app.state.Loadable
import li.gkd.app.subscription.RawSubscription
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.app.subscription.SubscriptionResult
import li.gkd.app.ui.subscription.subsDisplayName
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.component.GkAlertDialog
import li.gkd.app.ui.component.GkAppBarTextField
import li.gkd.app.ui.component.GkAppFilterContent
import li.gkd.app.ui.component.GkBatchActionMenuItem
import li.gkd.app.ui.component.GkDesktopKeyHandler
import li.gkd.app.ui.component.GkAppNameText
import li.gkd.app.ui.component.GkEmptyState
import li.gkd.app.ui.component.GkFilterIconButton
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkLoadingState
import li.gkd.app.ui.component.GkMatchingBanner
import li.gkd.app.ui.component.GkMultiSelectionActions
import li.gkd.app.ui.component.GkMultiSelectionTopAppBar
import li.gkd.app.ui.component.GkPullToRefreshBox
import li.gkd.app.ui.component.GkSettingItem
import li.gkd.app.ui.component.GkSubsAppCard
import li.gkd.app.ui.component.GkSwitch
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
import li.gkd.app.ui.platform.GkBackHandler
import li.gkd.app.ui.share.launchUi
import li.gkd.app.ui.style.itemHorizontalPadding
import li.gkd.app.ui.style.itemVerticalPadding
import li.gkd.app.ui.subscription.SubsAppListUiState
import li.gkd.app.ui.subscription.SubsAppListViewModel
import li.gkd.app.ui.subscription.SubsManageUiState
import li.gkd.app.ui.subscription.filterSubsApps
import li.gkd.app.util.ToastUtils
import li.gkd.db.SubsItem
import li.gkd.db.SubscriptionIds
import org.jetbrains.compose.resources.stringResource
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * 跳广告页：恢复 DustSkip 旧版液态玻璃界面（订阅行、更新频率卡、高级卡、搜索框与应用列表），
 * 数据与动作接上游逻辑：可同时开多个订阅（开第二个远程订阅走耗电提醒确认）、长按拖拽排序并进入
 * 多选批量删除、下拉/F5 刷新全部、添加订阅刷新中拦截。
 * 下面应用列表显示第一个开着的远程订阅，没有开着的就显示空态；点订阅行打开它的详情，
 * 多选模式下点行改为勾选。本地订阅也占一行（只有使用开关，没有编辑/删除/立即更新）。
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
    // 上游可同时开多个订阅；下面列表显示第一个开着的远程订阅。
    val enabledItem = remoteItems.firstOrNull { it.enable }
    val enabledId = enabledItem?.id

    val refreshing by SubscriptionRepository.updating.collectAsStateWithLifecycle()
    val refreshProgress by SubscriptionRepository.refreshing.collectAsStateWithLifecycle()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    val refreshAll: () -> Unit = {
        vm.scope.launchUi { vm.refreshSubscriptions().message()?.let { ToastUtils.show(it) } }
    }
    GkDesktopKeyHandler(Key.F5, onKey = refreshAll)
    val selectionState = vm.selection
    val selectionSnapshot by selectionState.state.collectAsStateWithLifecycle()
    val allIds = remember(subItems) { subItems.mapTo(mutableSetOf()) { it.id } }
    val selectedIds = selectionSnapshot.selectedKeys intersect allIds
    val isSelectedMode = selectionSnapshot.active
    GkBackHandler(isSelectedMode) { selectionState.clear() }
    LaunchedEffect(allIds, loadableState) {
        if (loadableState is Loadable.Ready) selectionState.retain(allIds)
    }
    val powerWarningItem by vm.powerWarningItemFlow.collectAsStateWithLifecycle()
    powerWarningItem?.let { item ->
        GkAlertDialog(
            title = { Text(text = stringResource(Res.string.subscription_battery_warning)) },
            text = {
                Column {
                    Text(text = stringResource(Res.string.subscription_multiple_enabled_warning))
                    Text(
                        text = stringResource(Res.string.subscription_battery_help),
                        modifier =
                            Modifier.clickable(
                                onClick = {
                                    vm.dismissPowerWarning()
                                    mainVm.navigator.openWebPage(AppLinks.BackgroundRunningHelp)
                                },
                            ),
                        textDecoration = TextDecoration.Underline,
                        color = MaterialTheme.colorScheme.primary,
                    )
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
    val addSubscription: () -> Unit = {
        if (refreshing) {
            ToastUtils.show(Res.string.subscription_refresh_wait_compact.getSync())
        } else {
            vm.scope.launchUi { mainVm.subsLinkDialog.request() }
        }
    }

    val refreshSub: (Long) -> Unit = { id ->
        vm.scope.launchUi { SubscriptionRepository.refresh(id).message()?.let { ToastUtils.show(it) } }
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
                SubscriptionRepository.addOrModifyRemote(newUrl, item.id)
                    .message()
                    ?.let { ToastUtils.show(it) }
            }
        }
    }

    // 没开着的订阅就不建应用列表 VM：之前这里用 667 兜底，667 已删时 VM 走失败态、关着时白白加载一份。
    val appListVm =
        if (enabledId != null) {
            viewModel(key = "subs-app-list-$enabledId") {
                SubsAppListViewModel(SubsAppListRoute(enabledId))
            }
        } else {
            null
        }
    val scope = appListVm?.scope
    val appListState by (appListVm?.uiState
        ?: remember { MutableStateFlow<Loadable<SubsAppListUiState>>(Loadable.Loading) })
        .collectAsStateWithLifecycle()
    val environment = rememberRuleControlEnvironment()
    val appInfoMap = environment.apps
    val visits = rememberVisitOrder()
    val searchStr by appListVm?.searchStr?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf("") }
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
                app.id.contains(searchStr, true) ||
                    (appInfoMap[app.id]?.name ?: app.name).orEmpty().contains(searchStr, true)
            }
        }
    var advancedExpanded by remember { mutableStateOf(false) }
    var frequencyExpanded by remember { mutableStateOf(false) }
    var filterExpanded by remember { mutableStateOf(false) }
    // 订阅行支持长按拖拽排序：拖动时直接改本地顺序，松手后把新顺序写库；
    // 长按同时进入多选（上游行为），拖动过则松手退出多选。
    val reorderSession = rememberReorderSession(subItems) { it.id }
    val canDragSubs = subItems.size > 1 && (reorderSession.dragging || !refreshing)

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
            if (isSelectedMode) {
                GkMultiSelectionTopAppBar(
                    selectedMode = true,
                    selectedCount = selectedIds.size,
                    onExitSelection = selectionState::clear,
                    scrollBehavior = scrollBehavior,
                    title = { Text(text = BottomNavItem.SkipAds.label) },
                    actions = {
                        GkMultiSelectionActions(
                            selected = selectionSnapshot.selectedKeys,
                            keys = allIds,
                            onSelectAll = selectionState::selectAll,
                            onInvert = selectionState::invert,
                            enabled = !refreshing && !reorderSession.dragging,
                        ) { dismiss ->
                            val canDeleteIds = selectedIds - SubscriptionIds.LOCAL
                            GkBatchActionMenuItem(
                                text =
                                    if (canDeleteIds.isEmpty())
                                        stringResource(
                                            Res.string.subscription_delete_except_local
                                        )
                                    else stringResource(Res.string.action_delete),
                                enabled = canDeleteIds.isNotEmpty(),
                                onDismiss = dismiss,
                                onClick = {
                                    val idsToDelete = canDeleteIds
                                    val text =
                                        Res.string.subscriptions_delete_confirmation.getSync(
                                            idsToDelete.size
                                        ) +
                                            if (SubscriptionIds.LOCAL in selectedIds)
                                                Res.string.subscriptions_local_excluded_suffix
                                                    .getSync()
                                            else ""
                                    vm.scope.launchUi {
                                        if (
                                            !mainVm.dialogRequests.confirm(
                                                Res.string.subscription_delete.getSync(),
                                                text,
                                                error = true,
                                            )
                                        )
                                            return@launchUi
                                        val result = vm.deleteSubscriptions(idsToDelete)
                                        if (result is SubscriptionResult.Success) {
                                            selectionState.removeDeleted(idsToDelete)
                                            ToastUtils.show(
                                                if (result.count > 0)
                                                    Res.string.subscriptions_deleted_count
                                                        .getSync(result.count)
                                                else
                                                    Res.string.selected_subscriptions_changed
                                                        .getSync(),
                                            )
                                        } else {
                                            result.message()?.let { ToastUtils.show(it) }
                                        }
                                    }
                                },
                            )
                        }
                    },
                )
            } else {
                GkTopAppBar(
                    scrollBehavior = scrollBehavior,
                    colors =
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            scrolledContainerColor = dialogFillColor.copy(alpha = 0.94f),
                        ),
                    title = { Text(text = BottomNavItem.SkipAds.label) },
                )
            }
        },
    ) { contentPadding ->
        GkPullToRefreshBox(
            modifier = Modifier.padding(contentPadding).fillMaxSize(),
            isRefreshing = refreshProgress,
            onRefresh = refreshAll,
        ) {
        LazyColumn(
            state = lazyListState,
            modifier = Modifier.fillMaxSize().then(Modifier.glassBackdrop()),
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
                if (subItems.isEmpty()) {
                    item("subs-empty") {
                        GkEmptyState(
                            text = stringResource(Res.string.subs_empty),
                            action = {
                                Button(onClick = addSubscription) {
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
                                    isSelectedMode = isSelectedMode,
                                    isChecked = item.id in selectedIds,
                                    refreshing = refreshing,
                                    onSelect = {
                                        if (isSelectedMode) {
                                            if (!refreshing && !reorderSession.dragging) {
                                                selectionState.toggle(item.id)
                                            }
                                        } else {
                                            mainVm.subsSheet.show(item.id)
                                        }
                                    },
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
                                                if (!isSelectedMode) {
                                                    selectionState.select(item.id)
                                                }
                                            },
                                            onDragStopped = {
                                                val result = reorderSession.finishDragging()
                                                if (result.moved) {
                                                    selectionState.clear()
                                                }
                                                result.reorderedItems?.let { reorderedItems ->
                                                    val changedItems =
                                                        reorderedItems.mapIndexedNotNull {
                                                            index, reorderedItem ->
                                                            reorderedItem
                                                                .copy(order = index)
                                                                .takeIf {
                                                                    it.order != reorderedItem.order
                                                                }
                                                        }
                                                    if (changedItems.isNotEmpty()) {
                                                        vm.scope.launchUi {
                                                            vm.updateOrder(changedItems)
                                                        }
                                                    }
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
                        // 已存的旧值（比如已删的每月）显示时回落到每天。
                        val effectiveInterval =
                            UpdateTimeOption.objects
                                .firstOrNull { it.value == store.updateSubsInterval }
                                ?.value ?: SubscriptionUpdateInterval.Daily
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
                                    onClick = addSubscription,
                                )
                                GkTextSwitch(
                                    title =
                                        stringResource(
                                            Res.string.subscription_battery_warning
                                        ),
                                    subtitle =
                                        stringResource(
                                            Res.string.subscription_battery_warning_setting
                                        ),
                                    checked = store.subsPowerWarn,
                                    onCheckedChange = vm::setPowerWarningEnabled,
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
                                GkSettingItem(
                                    title = stringResource(Res.string.app_rule_add),
                                    onClick = {
                                        mainVm.navigator.navigate(
                                            UpsertRuleGroupRoute(
                                                subsId = SubscriptionIds.LOCAL,
                                                groupKey = null,
                                                appId = "",
                                                forward = true,
                                            ),
                                        )
                                    },
                                )
                                GkSettingItem(
                                    title = stringResource(Res.string.global_rule_add),
                                    onClick = {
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
                                onValueChange = { appListVm?.setSearchStr(it) },
                                hint = stringResource(Res.string.app_search_hint),
                                modifier = Modifier.weight(1f),
                            )
                            if (searchStr.isNotEmpty()) {
                                GkIconButton(
                                    imageVector = GkIcons.Close,
                                    onClick = { appListVm?.setSearchStr("") },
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
                                    containerColor = dialogFillColor,
                                ) {
                                    GkAppFilterContent(
                                        sort = store.subsAppSort,
                                        groupType = store.subsAppGroupType,
                                        showBlockApps = store.subsAppShowBlock,
                                        onSort = { appListVm?.setSortType(it) },
                                        onAppGroup = { appListVm?.setAppGroupType(it) },
                                        onToggleBlock = { appListVm?.toggleShowBlockApps() },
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
                                        appListVm?.prepareSwitches(appState, setOf(app.id))
                                    scope?.launchUi {
                                        if (request != null) {
                                            appListVm?.applySwitches(request, setting)
                                                ?.failureMessage()
                                                ?.let { ToastUtils.show(it) }
                                        }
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
                                if (appListState is Loadable.Failure)
                                    stringResource(Res.string.subscription_load_failed)
                                else if (searchStr.isNotEmpty())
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
}

/** 一行一个订阅：名字、版本和更新时间、小的立即更新、使用开关、编辑、删除。长按卡片可拖拽排序。 */
@Composable
private fun SubsRow(
    item: SubsItem,
    raw: RawSubscription?,
    loadError: Exception?,
    refreshError: Exception?,
    selected: Boolean,
    isSelectedMode: Boolean,
    isChecked: Boolean,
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
                if (isSelectedMode) {
                    Checkbox(checked = isChecked, onCheckedChange = null)
                    Spacer(modifier = Modifier.width(4.dp))
                }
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
                if (!item.isLocal && item.updateUrl != null) {
                    TextButton(
                        onClick = onEdit,
                        enabled = !refreshing,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Text(text = stringResource(Res.string.action_edit))
                    }
                }
                if (!item.isLocal) {
                    TextButton(
                        onClick = onDelete,
                        modifier = Modifier.minimumInteractiveComponentSize(),
                    ) {
                        Text(
                            text = stringResource(Res.string.action_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (!item.isLocal && raw != null) {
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
private fun subsUpdateText(mtime: Long): String {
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
