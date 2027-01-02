package li.gkd.app.ui.home

import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import kotlinx.coroutines.flow.MutableStateFlow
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
import li.gkd.app.subscription.enabledSubscriptionHasRules
import li.gkd.app.subscription.matchesSearch
import li.gkd.app.subscription.subscriptionCardCheckedMillis
import li.gkd.app.subscription.subscriptionCompactDayTime
import li.gkd.app.ui.subscription.subsDisplayName
import li.gkd.app.ui.MainViewModel
import li.gkd.app.ui.platform.switchAutomator
import li.gkd.app.ui.component.GkAppBarTextField
import li.gkd.app.ui.component.showSubscriptionUpdateResult
import li.gkd.app.ui.component.GkAppFilterContent
import li.gkd.app.ui.component.GkAppNameText
import li.gkd.app.ui.component.GkEmptyState
import li.gkd.app.ui.component.GkFilterIconButton
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkIconButton
import li.gkd.app.ui.component.GkLoadingState
import li.gkd.app.ui.component.GkMatchingBanner
import li.gkd.app.ui.component.GkGroupedRow
import li.gkd.app.ui.component.GkSubsAppCard
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.component.GkTextMenu
import li.gkd.app.ui.component.GkTopAppBar
import li.gkd.app.ui.component.gkPageBottomSpace
import li.gkd.app.ui.component.rememberPinnedListScrollState
import li.gkd.app.ui.component.rememberReorderSession
import li.gkd.app.ui.component.rememberRuleControlEnvironment
import li.gkd.app.ui.image.GkAppIcon
import li.gkd.app.ui.navigation.ActionLogRoute
import li.gkd.app.ui.navigation.AdvancedPageRoute
import li.gkd.app.ui.navigation.SubsAppGroupListRoute
import li.gkd.app.ui.navigation.SubsAppListRoute
import li.gkd.app.ui.navigation.SubsCategoryRoute
import li.gkd.app.ui.navigation.SubsGlobalGroupListRoute
import li.gkd.app.ui.navigation.UpsertRuleGroupRoute
import li.gkd.app.ui.option.UpdateTimeOption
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
 * 跳广告页：标题右上高级（添加订阅 / 规则类别 / 全局规则 / 本地订阅），订阅行（每个订阅一行：名字、版本和更新时间、使用开关，底部状态和立即更新/编辑/删除，长按可拖拽排序），自动更新行，搜索框，开着那个订阅的应用列表。多选删除没恢复，订阅只能逐个删；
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
    val subsUpdateState by SubscriptionRepository.updateState.collectAsStateWithLifecycle()
    val subsUpdateStates by SubscriptionRepository.updateStates.collectAsStateWithLifecycle()
    val store by SettingsRepository.settings.collectAsStateWithLifecycle()
    // 跳过记录实时次数：action_log 数据库流，跳一次立刻涨。
    val todayCount by vm.todayCountState.collectAsStateWithLifecycle()
    val platform = dashboardPlatformState()

    val refreshSub: (Long) -> Unit = { id ->
        vm.scope.launchUi {
            mainVm.dialogRequests.showSubscriptionUpdateResult(
                vm.refreshSubscription(id),
                subsId = id,
            )
        }
    }
    val toggleUse: (SubsItem, Boolean) -> Unit = { item, enabled ->
        vm.scope.launchUi { vm.requestSubscriptionEnabled(item, enabled) }
    }
    val deleteSub: (SubsItem) -> Unit = { item ->
        vm.scope.launchUi {
            val confirmed =
                mainVm.dialogRequests.confirm(
                    Res.string.subscription_delete.getSync(),
                    // Deleting the subscription in use also stops its rules
                    // from matching; say so instead of the generic wording.
                    if (item.enable) {
                        Res.string.subs_delete_enabled_confirmation.getSync()
                    } else {
                        Res.string.subscriptions_delete_confirmation.getSync(1)
                    },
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
                    // 链接改完再重新下载校验，结果弹框显示。
                    mainVm.dialogRequests.showSubscriptionUpdateResult(
                        vm.refreshSubscription(item.id),
                        subsId = item.id,
                    )
                } else {
                    result.message()?.let { ToastUtils.show(it) }
                }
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
    val effectiveInterval =
        SubscriptionUpdateInterval.normalize(store.updateSubsInterval)
    val currentInterval = UpdateTimeOption.objects.findOption(effectiveInterval)
    return ScaffoldExt(
        navItem = BottomNavItem.SkipAds,
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            GkTopAppBar(
                scrollBehavior = scrollBehavior,
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = dialogFillColor.copy(alpha = 0.94f),
                    ),
                navigationIcon = {
                    li.gkd.app.ui.component.GkIconButton(
                        imageVector = GkIcons.ArrowBack,
                        onClick = mainVm.navigator::pop,
                    )
                },
                title = {
                        Text(
                            text = BottomNavItem.SkipAds.label,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Serif,
                            fontSize = 28.sp,
                            lineHeight = 34.sp,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    },
                actions = {
                    Box {
                        TextButton(onClick = { advancedExpanded = true }) {
                            Text(
                                text = stringResource(Res.string.advanced_settings) + " ›",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                        DropdownMenu(
                            expanded = advancedExpanded,
                            onDismissRequest = { advancedExpanded = false },
                            containerColor = dialogFillColor,
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.skip_advanced_title)) },
                                onClick = {
                                    advancedExpanded = false
                                    mainVm.navigator.navigate(AdvancedPageRoute)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.subscription_add)) },
                                onClick = {
                                    advancedExpanded = false
                                    vm.scope.launchUi {
                                        // 新加的订阅加完就是开着的，列表直接显示它，不用再选中。
                                        mainVm.subsLinkDialog.request()
                                    }
                                },
                            )
                            if (enabledId != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.rule_categories)) },
                                    onClick = {
                                        advancedExpanded = false
                                        mainVm.navigator.navigate(SubsCategoryRoute(enabledId))
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.global_rules)) },
                                    onClick = {
                                        advancedExpanded = false
                                        mainVm.navigator.navigate(
                                            SubsGlobalGroupListRoute(enabledId),
                                        )
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.subs_local)) },
                                onClick = {
                                    advancedExpanded = false
                                    mainVm.navigator.navigate(
                                        SubsAppListRoute(SubscriptionIds.LOCAL),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.app_rule_add)) },
                                onClick = {
                                    advancedExpanded = false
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
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.global_rule_add)) },
                                onClick = {
                                    advancedExpanded = false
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
            // 大圆圈与朗读页同大小同样式：圆内跳广告状态，只显示不带开关。
            item("skip-circle") {
                BoxWithConstraints(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val circleWidth = maxWidth
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Spacer(Modifier.height(8.dp))
                        // 没启用订阅、或启用的订阅没规则时圆圈不假开启：
                        // 服务与匹配都开着也如实显示无订阅。
                        // 订阅还没加载完不算开启，加载完再按真规则判定。
                        val subsReady = loadableState is Loadable.Ready
                        val hasEnabledRules = subsReady &&
                            enabledSubscriptionHasRules(
                                subItems.filter { it.enable }.map { it.id },
                                subsIdToRaw,
                                (loadableState as? Loadable.Ready)
                                    ?.value?.configSnapshot,
                            )
                        val skipActive = platform.serviceEnabled &&
                            store.enableMatch && hasEnabledRules
                        GkStatusCircle(
                            text = stringResource(
                                when {
                                    skipActive -> Res.string.circle_on
                                    platform.serviceEnabled &&
                                        store.enableMatch &&
                                        subsReady &&
                                        !hasEnabledRules ->
                                        Res.string.circle_no_subs
                                    // 服务常驻但匹配关着是暂停，
                                    // 不是已关闭。
                                    platform.serviceEnabled &&
                                        !store.enableMatch ->
                                        Res.string.skip_circle_paused
                                    else -> Res.string.circle_off
                                },
                            ),
                            active = skipActive,
                            circleSize = unifiedCircleSize(circleWidth, 1000.dp),
                            compact = false,
                            onClick = {
                                // 点圆圈开关跳广告匹配；服务没开时给真路径：
                                // 缺授权先去对应页面，授权齐了直接启动服务，
                                // 不再只弹一句提示让新装用户无路可走。
                                if (platform.serviceEnabled) {
                                    vm.toggleMatching()
                                } else {
                                    val route =
                                        platform.authorizationRoute(true, store)
                                    if (route != null) {
                                        mainVm.navigator.navigate(route)
                                    } else {
                                        switchAutomator()
                                    }
                                }
                            },
                            // 长按停服务：圆圈关闭只是暂停匹配，
                            // 服务常驻读事件要有真出口。
                            onLongClick = if (platform.serviceEnabled) {
                                { switchAutomator() }
                            } else {
                                null
                            },
                        )
                        if (platform.serviceEnabled) {
                            GkCircleHint(
                                text = stringResource(
                                    Res.string.skip_circle_hint,
                                ),
                            )
                        }
                        // 圆圈下面是记录入口：实时今日跳过次数，点进跳过记录。
                        GkCircleHint(
                            text = stringResource(
                                Res.string.skip_record_entry,
                                ((todayCount as? Loadable.Ready)?.value ?: 0).toString(),
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable {
                                    mainVm.navigator.navigate(ActionLogRoute())
                                }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            // 权限与工作模式一行在卡片上面（首页挪来），再订阅与规则。
            item("skip-permissions") {
                Column {
                    Spacer(Modifier.height(16.dp))
                    SkipAdsPermissionHeader(vm)
                    Spacer(Modifier.height(16.dp))
                }
            }
            item("matching-banner") { GkMatchingBanner(store.enableMatch, vm::enableMatching) }
            item("subs-update-status") {
                val statusText =
                    subsUpdateStatusText(subsUpdateState, store.lastSubsUpdateSuccessAt)
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val canRetry = subsUpdateCanRetry(subsUpdateState)
                    Text(
                        text = statusText.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color =
                            if (canRetry) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier.weight(1f)
                                .then(
                                    if (canRetry && statusText != null) {
                                        Modifier.clickable {
                                            // Retry the subscription that
                                            // actually failed, not whichever
                                            // one happens to be enabled.
                                            (subsUpdateState.failedId ?: enabledItem?.id)
                                                ?.let { refreshSub(it) }
                                        }
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(vertical = 6.dp),
                    )
                    Box {
                        TextButton(
                            onClick = { frequencyExpanded = true },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        ) {
                            Text(
                                text =
                                    stringResource(Res.string.update_frequency) +
                                        " · " +
                                        if (currentInterval == UpdateTimeOption.Pause) {
                                            stringResource(Res.string.update_auto_paused)
                                        } else {
                                            stringResource(currentInterval.labelResource)
                                        } +
                                        " ⌄",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        DropdownMenu(
                            expanded = frequencyExpanded,
                            onDismissRequest = { frequencyExpanded = false },
                            containerColor = dialogFillColor,
                        ) {
                            UpdateTimeOption.objects.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text =
                                                (if (option.value == effectiveInterval) "✓ " else "") +
                                                    stringResource(option.labelResource),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    },
                                    onClick = {
                                        vm.setUpdateInterval(option.value)
                                        frequencyExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
            }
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
                                    updateState =
                                        subsUpdateStates[item.id]
                                            ?: SubscriptionRepository.UpdateState(),
                                    persistedSuccessAt = store.lastSubsUpdateSuccessAt,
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
                // 没有开着的订阅：空状态跟在订阅行后面，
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
            if (enabledItem != null) {
                item("app-search") {
                    Card(
                        modifier =
                            Modifier.fillMaxWidth()
                                .padding(
                                    horizontal = itemHorizontalPadding,
                                    vertical = 4.dp,
                                ),
                        shape = RoundedCornerShape(28.dp),
                        colors = homeCardColors,
                        border = homeCardBorder,
                    ) {
                        Row(
                            modifier =
                Modifier.fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            GkIcon(
                                modifier = Modifier.height(20.dp),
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
                item("apps-intro") {
                    Text(
                        text = stringResource(Res.string.subs_apps_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier.padding(
                                horizontal = itemHorizontalPadding,
                                vertical = 6.dp,
                            ),
                    )
                }
                if (appListState is Loadable.Loading) {
                    item("apps-loading") { GkLoadingState() }
                }
                if (appState != null && configIndex != null) {
                    itemsIndexed(apps, { _, app -> app.id }) { index, app ->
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
                        GkGroupedRow(
                            first = index == 0,
                            last = index == apps.lastIndex,
                        ) {
                            GkSubsAppCard(
                                grouped = true,
                                appIcon = {
                                    Box(
                                        Modifier.size(40.dp)
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                                            .padding(5.dp),
                                        contentAlignment = Alignment.Center,
                                    ) { GkAppIcon(app.id, 30.dp) }
                                },
                                appName = { GkAppNameText(app.id, app.name) },
                                subsId = enabledItem.id,
                                rawApp = app,
                                enabledGroupCount = enabledGroupCount,
                                triggerSummary = null,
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
            item("skip-bottom-update") {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(16.dp))
                    GkBottomPillButton(
                        text = stringResource(Res.string.skip_bottom_update),
                        enabled = enabledItem != null && !refreshing,
                        onClick = { enabledItem?.let { refreshSub(it.id) } },
                    )
                }
            }
            gkPageBottomSpace()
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
    refreshing: Boolean,
    updateState: SubscriptionRepository.UpdateState,
    persistedSuccessAt: Long,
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
                .padding(horizontal = itemHorizontalPadding, vertical = 3.dp)
                .then(dragModifier),
        shape = RoundedCornerShape(20.dp),
        colors = homeCardColors,
        border = homeCardBorder,
        onClick = onSelect,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = subsDisplayName(item.id, raw),
                    style = MaterialTheme.typography.bodyLarge,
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
            // 底部行：状态与操作同一行，卡片只留主要内容。
            val subsFailed =
                raw != null &&
                    (refreshError != null ||
                        updateState.status ==
                            SubscriptionRepository.UpdateStatus.Failure)
            val subsUpdating =
                updateState.status == SubscriptionRepository.UpdateStatus.Updating
            val statusLine: @Composable (Modifier) -> Unit = { textModifier ->
                if (raw != null) {
                    Row(
                        modifier = textModifier,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(8.dp).clip(CircleShape)
                                .background(
                                    if (subsFailed) MaterialTheme.colorScheme.error
                                    else Color(0xFF2E9E63)
                                )
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text =
                                if (subsUpdating) {
                                    stringResource(Res.string.subs_updating)
                                } else if (subsFailed) {
                                    stringResource(Res.string.subs_update_failed_tap)
                                } else {
                                    stringResource(
                                        Res.string.subs_version_update,
                                        stringResource(
                                            Res.string.version_prefixed,
                                            raw.version.toString(),
                                        ),
                                        subsCardTimesText(
                                            updateState,
                                            persistedSuccessAt,
                                            item.enable,
                                            item.mtime,
                                        ),
                                    )
                                },
                            style = MaterialTheme.typography.bodyMedium,
                            color =
                                if (subsFailed) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            autoSize =
                                TextAutoSize.StepBased(
                                    minFontSize = 9.sp,
                                    maxFontSize = 14.sp,
                                ),
                            modifier =
                                if (subsFailed) {
                                    Modifier.clickable(
                                        enabled = !refreshing,
                                        onClick = onRefresh,
                                    )
                                } else {
                                    Modifier
                                },
                        )
                    }
                } else {
                    Text(
                        text = (loadError ?: refreshError)?.messageResource().orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = textModifier,
                    )
                }
            }
            val editDeleteButtons: @Composable () -> Unit = {
                TextButton(
                    onClick = onRefresh,
                    enabled = !refreshing,
                    modifier = Modifier.height(24.dp),
                    contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.subs_update_now),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                // 链接能改：667 也能改，后备链不动；没链接的订阅没有编辑入口。
                if (item.updateUrl != null) {
                    TextButton(
                        onClick = onEdit,
                        enabled = !refreshing,
                        modifier = Modifier.height(24.dp),
                        contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                    ) {
                        Text(
                            text = stringResource(Res.string.action_edit),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.height(24.dp),
                    contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.action_delete),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                statusLine(Modifier.weight(1f))
                editDeleteButtons()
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
                        modifier = Modifier.height(28.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(text = stringResource(Res.string.action_retry))
                    }
                }
            }
        }
    }
}

/**
 * 订阅卡底部两个时间一行缩短：更新时间是这版规则的获得时间
 * （mtime，拿到新版才变），检查时间是上次查有没有新版成功的
 * 时间，没查过只写更新时间。今天只写时刻，跨天带日期。
 * 例：v671 · 12-26 07:28更新 · 15:41已检查。
 */
@Composable
fun subsCardTimesText(
    state: SubscriptionRepository.UpdateState,
    persistedSuccessAt: Long,
    isEnabled: Boolean,
    mtime: Long,
): String {
    val updatedText =
        stringResource(Res.string.subs_card_updated_at, subsDayTimeText(mtime))
    val checkedAt =
        subscriptionCardCheckedMillis(state, persistedSuccessAt, isEnabled)
            ?: return updatedText
    return updatedText +
        " · " +
        stringResource(Res.string.subs_card_checked_at, subsDayTimeText(checkedAt))
}

/** 今天只写时刻“15:41”，跨天带日期“12-26 07:28”，一行放下。 */
fun subsDayTimeText(atMillis: Long): String =
    subscriptionCompactDayTime(
        atMillis,
        System.currentTimeMillis(),
        ZoneId.systemDefault(),
    )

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

/** Failure reason wording for the visible update status. */
@Composable
fun subsFailureText(
    failure: SubscriptionRepository.UpdateFailure,
): String =
    stringResource(
        when (failure) {
            SubscriptionRepository.UpdateFailure.Network ->
                Res.string.subs_failure_network
            SubscriptionRepository.UpdateFailure.Request ->
                Res.string.subs_failure_request
            SubscriptionRepository.UpdateFailure.Parse ->
                Res.string.subs_failure_parse
            SubscriptionRepository.UpdateFailure.Seed ->
                Res.string.subs_failure_seed
            else -> Res.string.subs_failure_other
        },
    )

/** Clock/date wording for the last successful update. */
@Composable
fun subsLastSuccessText(atMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val dateTime = Instant.ofEpochMilli(atMillis).atZone(zone)
    val text =
        if (dateTime.toLocalDate() == LocalDate.now(zone)) {
            dateTime.format(DateTimeFormatter.ofPattern("HH:mm"))
        } else {
            dateTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        }
    return stringResource(Res.string.subs_last_success, text)
}

/** Clock/date wording for the last successful check (no new version synced). */
@Composable
fun subsLastCheckedText(atMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val dateTime = Instant.ofEpochMilli(atMillis).atZone(zone)
    val text =
        if (dateTime.toLocalDate() == LocalDate.now(zone)) {
            dateTime.format(DateTimeFormatter.ofPattern("HH:mm"))
        } else {
            dateTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        }
    return stringResource(Res.string.subs_last_checked, text)
}

/**
 * One visible update status line shared by home and the subscription
 * page: updating, updated just now (with rule version), failed with
 * a reason and tap-to-retry, otherwise the last successful time.
 * Null when there is nothing to show yet.
 */
@Composable
fun subsUpdateStatusText(
    state: SubscriptionRepository.UpdateState,
    lastSuccessAt: Long,
): String? =
    when (state.status) {
        SubscriptionRepository.UpdateStatus.Updating ->
            stringResource(Res.string.subs_updating)
        SubscriptionRepository.UpdateStatus.Failure ->
            stringResource(
                Res.string.subs_update_failed_retry,
                subsFailureText(state.failure),
            )
        SubscriptionRepository.UpdateStatus.Success ->
            if (state.failedCount > 0) {
                stringResource(
                    Res.string.subs_update_partial_retry,
                    subsFailureText(state.failure),
                )
            } else if (
                System.currentTimeMillis() - state.atMillis < 5 * 60 * 1000L
            ) {
                when {
                    state.synced && state.version > 0 ->
                        stringResource(
                            Res.string.subs_updated_just_now_version,
                            state.version.toString(),
                        )
                    state.synced -> stringResource(Res.string.subs_updated_just_now)
                    state.version > 0 ->
                        stringResource(
                            Res.string.subs_checked_latest_version,
                            state.version.toString(),
                        )
                    else -> stringResource(Res.string.subs_checked_just_now)
                }
            } else if (state.synced) {
                subsLastSuccessText(state.atMillis)
            } else {
                subsLastCheckedText(state.atMillis)
            }
        SubscriptionRepository.UpdateStatus.Idle ->
            if (lastSuccessAt > 0L) subsLastCheckedText(lastSuccessAt) else null
    }

/** Whether tapping the status line should retry the update. */
fun subsUpdateCanRetry(state: SubscriptionRepository.UpdateState): Boolean =
    state.status == SubscriptionRepository.UpdateStatus.Failure ||
        (state.status == SubscriptionRepository.UpdateStatus.Success &&
            state.failedCount > 0)
