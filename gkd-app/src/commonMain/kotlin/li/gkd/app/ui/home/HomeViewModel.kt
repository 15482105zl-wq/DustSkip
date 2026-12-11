package li.gkd.app.ui.home

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.state.Loadable
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.app.subscription.SubscriptionResult
import li.gkd.app.ui.component.MultiSelectionState
import li.gkd.app.ui.page.BackupDialog
import li.gkd.app.ui.state.BaseViewModel
import li.gkd.app.ui.subscription.SubsManageUiState
import li.gkd.db.Db
import li.gkd.db.SubsItem
import li.gkd.db.SubscriptionIds

/** Business state owned by the HomeRoute navigation entry. */
class HomeViewModel : BaseViewModel() {
    val settingsDialogVisible: StateFlow<Boolean>
        field = MutableStateFlow(false)

    fun setSettingsDialogVisible(value: Boolean) {
        settingsDialogVisible.value = value
    }

    val selection = MultiSelectionState<Long>()

    val backupDialog: StateFlow<BackupDialog?>
        field = MutableStateFlow(null)

    fun setBackupDialog(value: BackupDialog?) {
        backupDialog.value = value
    }

    val showRestrictionDetails: StateFlow<Boolean>
        field = MutableStateFlow(false)

    fun setShowRestrictionDetails(value: Boolean) {
        showRestrictionDetails.value = value
    }

    /** 跳广告页当前选中的订阅 id：默认 667，删了就由页面回落到 667 或空态。 */
    val selectedSubsId: StateFlow<Long>
        field = MutableStateFlow(667L)

    fun selectSubsId(id: Long) {
        selectedSubsId.value = id
    }

    /** 刚加好的订阅直接选中，省得用户加完还要再点一行去找它。 */
    suspend fun selectSubsByUrl(url: String) {
        Db.subsItemDao.queryAll().firstOrNull { it.updateUrl == url }?.let {
            selectSubsId(it.id)
        }
    }

    init {
        // 启动时对一次账：多个订阅开着就只留当前选中的（默认 667），其余关掉。
        scope.launch {
            SubscriptionRepository.reconcileSingleActiveSubscription(selectedSubsId.value)
        }
    }

    val homeState =
        HomeState(
            onTabChanged = { tab ->
                if (tab != BottomNavItem.SkipAds) selection.clear()
            },
        )
    val todayCountState =
        HomeDataSources.observeTodayCount()
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), Loadable.Loading)

    val powerWarningItemFlow: StateFlow<SubsItem?>
        field = MutableStateFlow(null)

    val subscriptionsState: StateFlow<Loadable<SubsManageUiState>> =
        SubscriptionRepository.snapshotFlow
            .flatMapLatest { snapshotState ->
                when (snapshotState) {
                    Loadable.Loading -> flowOf(Loadable.Loading)
                    is Loadable.Failure -> flowOf(snapshotState)
                    is Loadable.Ready ->
                        combine(
                                Db.subsItemDao.query(),
                                Db.ruleTriggerStatsDao.observe(),
                            ) { subItems, records ->
                                SubsManageUiState(
                                    subItems = subItems,
                                    subscriptions = snapshotState.value.subscriptions,
                                    loadErrors = snapshotState.value.loadErrors,
                                    refreshErrors = snapshotState.value.updateErrors,
                                    triggerCounts =
                                        records
                                            .groupBy { it.subsId }
                                            .mapValues { (_, rows) ->
                                                rows.sumOf { it.triggerCount }
                                            },
                                )
                            }
                            .map<SubsManageUiState, Loadable<SubsManageUiState>> {
                                Loadable.Ready(it)
                            }
                            .catch { emit(Loadable.Failure(it)) }
                }
            }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), Loadable.Loading)

    fun setUpdateInterval(value: Long) {
        SettingsRepository.updateSettings { it.copy(updateSubsInterval = value) }
    }

    fun setPowerWarningEnabled(enabled: Boolean) {
        SettingsRepository.updateSettings { it.copy(subsPowerWarn = enabled) }
    }

    fun toggleMatching() {
        SettingsRepository.updateSettings { it.copy(enableMatch = !it.enableMatch) }
    }

    fun enableMatching() {
        SettingsRepository.updateSettings { it.copy(enableMatch = true) }
    }

    suspend fun refreshSubscriptions() = SubscriptionRepository.refresh()

    suspend fun refreshSubscription(id: Long) = SubscriptionRepository.refresh(id)

    suspend fun deleteSubscriptions(ids: Set<Long>): SubscriptionResult =
        SubscriptionRepository.delete(*(ids - SubscriptionIds.LOCAL).toLongArray())

    suspend fun updateOrder(items: List<SubsItem>) = Db.subsItemDao.batchUpdateOrder(items)

    suspend fun requestSubscriptionEnabled(item: SubsItem, enabled: Boolean) {
        if (enabled) {
            // 一次只能开一个：开这个之前，先把其余远程订阅关掉。
            SubscriptionRepository.disableOtherRemoteSubscriptions(item.id)
            // 开哪个就显示哪个：列表显示的是选中的订阅，不选中它，列表还停在原来那个上面。
            selectSubsId(item.id)
        }
        if (!SubscriptionRepository.requestEnabled(item.id, enabled)) {
            powerWarningItemFlow.value = item
        }
    }

    fun dismissPowerWarning() {
        powerWarningItemFlow.value = null
    }

    suspend fun confirmPowerWarning() {
        val item = powerWarningItemFlow.value ?: return
        powerWarningItemFlow.value = null
        // 提醒是关别人之前弹出来的：确认启用前，同样先把其余远程订阅关掉。
        SubscriptionRepository.disableOtherRemoteSubscriptions(item.id)
        SubscriptionRepository.requestEnabled(item.id, true, confirmed = true)
    }
}
