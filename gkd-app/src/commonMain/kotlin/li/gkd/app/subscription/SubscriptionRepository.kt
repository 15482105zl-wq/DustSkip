package li.gkd.app.subscription

import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import li.gkd.app.logging.LogUtils
import li.gkd.app.logging.logText
import li.gkd.app.network.NetworkClients
import li.gkd.app.network.isNetworkRequestAllowed
import li.gkd.app.network.logNetworkFailure
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.state.Loadable
import li.gkd.app.state.MutexState
import li.gkd.app.storage.appStorage
import li.gkd.db.Db
import li.gkd.db.SubsItem
import li.gkd.db.SubscriptionConfigStore
import li.gkd.db.SubscriptionIds
import li.songe.codeorigin.CallSite
import li.songe.json5.Json5ParseException
import li.songe.json5.decodeFromJson5String

object SubscriptionRepository {
    val files by lazy { FileSubscriptionFiles(appStorage().subscription) }

    private val updateMutex = MutexState()

    val snapshotFlow: StateFlow<Loadable<SubscriptionSnapshot>>
        field = MutableStateFlow<Loadable<SubscriptionSnapshot>>(Loadable.Loading)
    val refreshing: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** Visible subscription update state for home and subscription pages. */
    enum class UpdateStatus { Idle, Updating, Success, Failure }

    enum class UpdateFailure { None, Network, Request, Parse, Seed, Other }

    data class UpdateState(
        val status: UpdateStatus = UpdateStatus.Idle,
        val atMillis: Long = 0L,
        val version: Int = 0,
        val failedCount: Int = 0,
        val failure: UpdateFailure = UpdateFailure.None,
        /** True only when a newer subscription was actually synced down. */
        val synced: Boolean = false,
        /** Aggregate state only: the enabled subscription a retry should target. */
        val failedId: Long? = null,
    )

    /**
     * Page-top aggregate: only enabled remote subscriptions count here, so a
     * disabled subscription failing in a background refresh-all never turns
     * the page top into a failure the user cannot clear.
     */
    val updateState: StateFlow<UpdateState>
        field = MutableStateFlow(UpdateState())

    /** Per-subscription update state; each row shows only its own result. */
    val updateStates: StateFlow<Map<Long, UpdateState>>
        field = MutableStateFlow(emptyMap())

    private fun setUpdateState(id: Long, state: UpdateState) {
        updateStates.value = updateStates.value + (id to state)
    }

    val updating
        get() = updateMutex.state

    val isBusy: Boolean
        get() = updating.value

    private const val SUBS_667_PRIMARY_URL =
        "https://gkd-subscription-667.pages.dev/gkd.json5"
    private const val SUBS_667_LEGACY_URL = "https://gkd667.vv.ax/gkd.json5"

    /**
     * 667 订阅的后备更新地址（作者 Lin-arm 的 README 明示可用，按作者标注的顺序排）。
     * 主地址打不开时按顺序依次尝试，只在运行时拉取，不随包分发文件。
     */
    private val subs667FallbackUrls =
        listOf(
            "https://fastly.jsdelivr.net/gh/Lin-arm/GKD_subscription@main/dist/gkd.json5",
            "https://xget.xi-xu.me/gh/Lin-arm/GKD_subscription/raw/main/dist/gkd.json5",
            "https://cdn.jsdelivr.net/gh/Lin-arm/GKD_subscription@main/dist/gkd.json5",
            "https://raw.githubusercontent.com/Lin-arm/GKD_subscription/main/dist/gkd.json5",
        )

    suspend fun existingUpdateUrls(): Set<String> =
        Db.subsItemDao.queryAll().mapNotNullTo(mutableSetOf()) { it.updateUrl }

    /**
     * Fallback failure for the aggregate update-result dialog,
     * restricted to currently enabled, non-local subscriptions.
     */
    suspend fun fallbackFailureState(): UpdateState? {
        val enabledIds =
            Db.subsItemDao.queryAll()
                .filter { it.enable }
                .mapTo(mutableSetOf()) { it.id }
        return subscriptionFallbackFailureState(
            updateStates.value,
            enabledIds,
        )
    }

    suspend fun initialize(defaults: SubscriptionDefaults) =
        withContext(Dispatchers.IO) {
            // 首次安装时订阅表是空的：先记下来，后面只在首次安装种内置 667。
            // 用户明确删掉 667 后表里还有本地订阅，不会重种。
            val isFirstInstall =
                updateMutex.withStateLock {
                    snapshotFlow.value = Loadable.Loading
                    try {
                        migrate667UpdateUrl()
                        val items = Db.subsItemDao.queryAll()
                        refreshRawSubscriptions(
                            items = items,
                            previous = SubscriptionSnapshot(),
                            creationDefaults = defaults,
                        )
                        items.isEmpty()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        snapshotFlow.value = Loadable.Failure(e)
                        throw e
                    }
                }
            ensureLocalSubscription(defaults.localName)
            ensureEmbeddedSubscription(isFirstInstall)
        }

    /**
     * 存量迁移：库里 667 的链接还是已停用的 gkd667.vv.ax 时，换成直连地址。
     * 只认准这一个死地址，用户自己改过的其它链接一概不动；换完下次启动就不再匹配，
     * 所以是幂等的。迁移失败也不阻塞启动（兜底链本身也能让存量用户更新成功）。
     * 调用方需已持有 updateMutex。
     */
    private suspend fun migrate667UpdateUrl() {
        try {
            Db.subsItemDao.queryAll()
                .firstOrNull { it.id == 667L && it.updateUrl == SUBS_667_LEGACY_URL }
                ?.let {
                    Db.subsItemDao.update(it.copy(updateUrl = SUBS_667_PRIMARY_URL))
                    LogUtils.i("667 订阅链接已从 vv.ax 迁移到 pages.dev")
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogUtils.i("667 订阅链接迁移失败: ${e.message}")
        }
    }

    /**
     * 内嵌订阅 seeding：只在首次安装种一次——数据库里没有 id 667 时，把 APK 资产里的快照
     * 落盘并启用，开箱即跳广告。之后每天按 updateUrl 自动同步（运行时已有机制）。
     * 用户明确删掉 667 后不再重种（那时表里已有本地订阅，不是首次安装）。
     */
    /** 首次种子失败标记：有它下次启动/点重试继续种，用户删 667 时清掉。 */
    private fun seedFailureMarker() =
        appStorage().subscription.resolve(".667-seed-failed")

    private suspend fun ensureEmbeddedSubscription(isFirstInstall: Boolean) =
        withContext(Dispatchers.IO) {
            updateMutex.withStateLock {
                val marker = seedFailureMarker()
                if (!isFirstInstall && !marker.exists()) {
                    return@withStateLock
                }
                // 先落标记再种：本地订阅已建、667 还没种上时进程被杀，
                // 下次启动表里已有本地订阅、不再算首次安装，
                // 没有标记就永远不重种。标记在种成功并回读确认后才删，
                // 用户明确删 667 时也会清掉，不会把删掉的又种回来。
                try {
                    marker.parentFile?.mkdirs()
                    if (!marker.exists()) {
                        marker.writeText(
                            "${System.currentTimeMillis()} seeding",
                        )
                    }
                } catch (e: Exception) {
                    LogUtils.w("内嵌订阅 seeding 标记写入失败: ${e.message}")
                }
                // 首次种子失败重试：同一次启动内试 3 次（资产读/
                // 解析/落盘的瞬时失败），仍失败写标记+页面提示，
                // 下次启动或点重试再种，不再一次失败永久没订阅。
                var lastError: Exception? = null
                repeat(3) {
                    try {
                        val items = Db.subsItemDao.queryAll()
                        if (items.any { it.id == 667L }) {
                            marker.delete()
                            return@withStateLock
                        }
                        val text = loadEmbeddedSubscriptionText()
                            ?: throw IllegalStateException(
                                "embedded subscription missing",
                            )
                        val subscription = RawSubscriptionParser.parse(text)
                        if (subscription.id != 667L) {
                            throw IllegalStateException(
                                "embedded subscription id mismatch",
                            )
                        }
                        saveLocked(
                            subscription = subscription,
                            newItem =
                                SubsItem(
                                    id = 667L,
                                    updateUrl = SUBS_667_PRIMARY_URL,
                                    order = 1,
                                    enable = true,
                                ),
                            insertItem = true,
                        )
                        // 回读确认 667 真落库了才删标记，写一半被中断
                        // 或落库没生效时标记留着，下次启动继续种。
                        if (Db.subsItemDao.queryAll().none { it.id == 667L }) {
                            throw IllegalStateException(
                                "embedded subscription seed not persisted",
                            )
                        }
                        marker.delete()
                        if (updateStates.value[667L]?.failure ==
                            UpdateFailure.Seed
                        ) {
                            setUpdateState(
                                667L,
                                UpdateState(
                                    status = UpdateStatus.Success,
                                    atMillis = System.currentTimeMillis(),
                                    version = subscription.version,
                                    synced = true,
                                ),
                            )
                            if (updateState.value.failedId == 667L) {
                                updateState.value = updateState.value.copy(
                                    status = UpdateStatus.Success,
                                    failure = UpdateFailure.None,
                                    failedCount = 0,
                                    failedId = null,
                                )
                            }
                        }
                        return@withStateLock
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = e
                        LogUtils.w("内嵌订阅 seeding 失败将重试: ${e.message}")
                    }
                }
                // 提示：跳广告页顶部失败状态+重试按钮（重试走
                // refresh(667)，那里会再种一次），日志留痕。
                try {
                    marker.parentFile?.mkdirs()
                    marker.writeText(
                        "${System.currentTimeMillis()} ${lastError?.message}",
                    )
                } catch (e: Exception) {
                    LogUtils.w("内嵌订阅 seeding 标记写入失败: ${e.message}")
                }
                val failed = UpdateState(
                    status = UpdateStatus.Failure,
                    atMillis = System.currentTimeMillis(),
                    failedCount = 1,
                    failure = UpdateFailure.Seed,
                    failedId = 667L,
                )
                setUpdateState(667L, failed)
                updateState.value = failed
                LogUtils.w("内嵌订阅 seeding 最终失败: ${lastError?.message}")
            }
        }

    private suspend fun ensureLocalSubscription(initialName: String) =
        withContext(Dispatchers.IO) {
            updateMutex.withStateLock {
                try {
                    val items = Db.subsItemDao.queryAll()
                    if (snapshotFlow.value !is Loadable.Ready) {
                        refreshRawSubscriptions(
                            items = items,
                            previous = SubscriptionSnapshot(),
                        )
                    }
                    if (items.any { it.id == SubscriptionIds.LOCAL }) return@withStateLock
                    val item =
                        SubsItem(
                            id = SubscriptionIds.LOCAL,
                            order = items.minByOrNull { it.order }?.order ?: 0,
                        )
                    if (files.readBytes(SubscriptionIds.LOCAL) != null) {
                        Db.subsItemDao.upsert(item)
                        refreshRawSubscriptions(listOf(item))
                    } else {
                        saveLocked(
                            subscription =
                                RawSubscription(
                                    id = SubscriptionIds.LOCAL,
                                    name = initialName,
                                    version = 0,
                                ),
                            newItem = item,
                            insertItem = true,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (snapshotFlow.value !is Loadable.Ready) {
                        snapshotFlow.value = Loadable.Failure(e)
                    }
                    throw e
                }
            }
        }

    suspend fun awaitSnapshot(): SubscriptionSnapshot {
        return when (val state = snapshotFlow.first { it !is Loadable.Loading }) {
            Loadable.Loading ->
                throw SubscriptionException(SubscriptionFailureReason.SubscriptionNotLoaded)
            is Loadable.Failure -> throw state.cause
            is Loadable.Ready -> state.value
        }
    }

    suspend fun captureBackup(): SubscriptionBackupSnapshot =
        withContext(Dispatchers.IO) {
            // Initialization needs this same lock; wait for it before acquiring the lock.
            awaitSnapshot()
            updateMutex.withStateLock {
                SubscriptionBackupSnapshot(
                    configuration = SubscriptionConfigStore.capture(),
                    subscriptions = awaitSnapshot().subscriptions.values.toList(),
                )
            }
        }

    /**
     * Keeps backup file changes and compensation exclusive with subscription updates. The block
     * owns the database transaction and uses SubscriptionPersistence directly.
     */
    suspend fun <T> withBackupTransaction(
        subscriptions: List<RawSubscription>,
        block: suspend (List<RawSubscription>) -> T,
    ): T =
        withContext(Dispatchers.IO) {
            updateMutex.withStateLock {
                val previous =
                    snapshotFlow.value.value ?: refreshRawSubscriptions(Db.subsItemDao.queryAll())
                val prepared = subscriptions.map { prepareSubscription(it, previous) }
                // Waiting for an in-flight refresh remains cancellable; an accepted restore
                // completes.
                withContext(NonCancellable) {
                    try {
                        val result = block(prepared)
                        refreshRawSubscriptions(
                            items = Db.subsItemDao.queryAll(),
                            previous = SubscriptionSnapshot(),
                        )
                        result
                    } catch (error: Throwable) {
                        // Compensation can itself fail: publish what is actually readable from
                        // disk.
                        runCatching {
                                refreshRawSubscriptions(
                                    items = Db.subsItemDao.queryAll(),
                                    previous = SubscriptionSnapshot(),
                                )
                            }
                            .exceptionOrNull()
                            ?.let(error::addSuppressed)
                        throw error
                    }
                }
            }
        }

    /** Enables or disables a subscription. Always returns true. */
    suspend fun requestEnabled(id: Long, enabled: Boolean): Boolean =
        updateMutex.withStateLock {
            val items = Db.subsItemDao.queryAll()
            if (items.none { it.id == id }) {
                throw SubscriptionException(
                    SubscriptionFailureReason.SubscriptionMissingId,
                    listOf(id.toString()),
                )
            }
            Db.subsItemDao.updateEnable(id, enabled)
            reconcileAggregateUpdateState()
            true
        }

    /**
     * The aggregate failure must always belong to a currently enabled
     * subscription: disabling (or deleting) the failed one clears it, and
     * enabling a subscription whose last refresh failed surfaces that
     * failure again instead of leaving the page top stale.
     * Caller must hold updateMutex.
     */
    private suspend fun reconcileAggregateUpdateState() {
        val enabledIds =
            Db.subsItemDao.queryAll()
                .filter { it.enable && !it.isLocal }
                .mapTo(mutableSetOf()) { it.id }
        val aggregate = updateState.value
        val failedId = aggregate.failedId
        when {
            failedId != null && failedId !in enabledIds ->
                updateState.value = UpdateState()
            aggregate.status == UpdateStatus.Idle -> {
                val failedEnabled =
                    enabledIds.firstNotNullOfOrNull { id ->
                        updateStates.value[id]?.takeIf {
                            it.status == UpdateStatus.Failure
                        }?.let { id to it }
                    }
                if (failedEnabled != null) {
                    updateState.value =
                        failedEnabled.second.copy(failedCount = 1, failedId = failedEnabled.first)
                }
            }
        }
    }

    /**
     * 一次只能开一个：开某个订阅之前，先把其余已开的远程订阅关掉。
     */
    suspend fun disableOtherRemoteSubscriptions(exceptId: Long) =
        updateMutex.withStateLock {
            Db.subsItemDao.queryAll()
                .filter { it.id != exceptId && it.enable && !it.isLocal }
                .forEach { Db.subsItemDao.updateEnable(it.id, false) }
            reconcileAggregateUpdateState()
        }

    /**
     * 启动时对一次账：多个远程订阅开着，就只留 keepId（默认 667）；
     * 选中的那个没开时留第一个开着的，不会把订阅全关掉。
     */
    suspend fun reconcileSingleActiveSubscription(keepId: Long) =
        updateMutex.withStateLock {
            val enabledRemote = Db.subsItemDao.queryAll().filter { it.enable && !it.isLocal }
            if (enabledRemote.size <= 1) return@withStateLock
            val keep = enabledRemote.firstOrNull { it.id == keepId } ?: enabledRemote.first()
            enabledRemote
                .filter { it.id != keep.id }
                .forEach { Db.subsItemDao.updateEnable(it.id, false) }
            reconcileAggregateUpdateState()
        }

    suspend fun saveWithItem(
        subscription: RawSubscription,
        defaultItem: SubsItem,
    ) =
        withContext(Dispatchers.IO) {
            require(subscription.id == defaultItem.id) {
                throw SubscriptionException(
                    SubscriptionFailureReason.SubscriptionItemIdMismatch,
                    listOf(subscription.id.toString(), defaultItem.id.toString()),
                )
            }
            updateMutex.withStateLock {
                val currentItem = Db.subsItemDao.queryAll().find { it.id == subscription.id }
                saveLocked(
                    subscription = subscription,
                    newItem = currentItem ?: defaultItem,
                    insertItem = currentItem == null,
                )
            }
        }

    // Configuration commands share the subscription lock so an update cannot change
    // category membership between validating the displayed snapshot and writing.
    suspend fun <T> withSubscriptionSnapshot(
        expected: RawSubscription,
        action: suspend (RawSubscription) -> T,
    ): T = withSubscriptionSnapshots(listOf(expected)) { action(expected) }

    suspend fun <T> withSubscription(
        id: Long,
        action: suspend (RawSubscription) -> T,
    ): T = updateMutex.withStateLock { action(requireSubscription(id)) }

    suspend fun <T> withSubscriptionSnapshots(
        expected: Collection<RawSubscription>,
        action: suspend () -> T,
    ): T = updateMutex.withStateLock {
        expected.forEach { subscription ->
            val current =
                requireSnapshot(subscription.id).subscriptions[subscription.id]
                    ?: throw SubscriptionException(SubscriptionFailureReason.SubscriptionMissing)
            check(current == subscription) {
                throw SubscriptionException(SubscriptionFailureReason.SubscriptionContentConflict)
            }
        }
        action()
    }

    suspend fun saveCategory(
        expected: RawSubscription,
        categoryKey: Int?,
        name: String,
        description: String,
    ): SubscriptionEditResult<Boolean> =
        editSubscription(expected.id) { current ->
            if (current != expected) {
                SubscriptionEditResult.Rejected(
                    SubscriptionFailureReason.SubscriptionPreviewConflict,
                )
            } else {
                CategoryPolicy.previewEdit(current, categoryKey, name, description)
            }
        }

    suspend fun deleteCategory(expected: RawSubscription, categoryKey: Int): Boolean =
        deleteCategories(expected, setOf(categoryKey))

    suspend fun deleteCategories(expected: RawSubscription, categoryKeys: Set<Int>): Boolean =
        update(expected.id) { current ->
            require(current.isLocal) {
                throw SubscriptionException(
                    SubscriptionFailureReason.RemoteCategoryDeleteUnsupported,
                )
            }
            check(current == expected) {
                throw SubscriptionException(SubscriptionFailureReason.SubscriptionContentConflict)
            }
            current.edit {
                categoryKeys.forEach { categoryKey ->
                    check(removeCategory(categoryKey) != null) {
                        throw SubscriptionException(SubscriptionFailureReason.CategoryMissing)
                    }
                }
            }
        }

    suspend fun update(
        id: Long,
        transform: (RawSubscription) -> RawSubscription,
    ): Boolean =
        withContext(Dispatchers.IO) {
            var changed = false
            updateMutex.withStateLock {
                val current = requireSubscription(id)
                val next = transform(current)
                require(next.id == id) {
                    throw SubscriptionException(
                        SubscriptionFailureReason.SubscriptionIdImmutable,
                        listOf(id.toString(), next.id.toString()),
                    )
                }
                if (next == current) return@withStateLock
                saveLocked(next)
                changed = true
            }
            changed
        }

    suspend fun editSubscription(
        id: Long,
        transform: (RawSubscription) -> SubscriptionEditResult<RawSubscription>,
    ): SubscriptionEditResult<Boolean> =
        withContext(Dispatchers.IO) {
            updateMutex.withStateLock {
                val snapshot =
                    when (val state = snapshotFlow.value) {
                        Loadable.Loading ->
                            return@withStateLock SubscriptionEditResult.Rejected(
                                SubscriptionFailureReason.SubscriptionNotLoadedId,
                                listOf(id.toString()),
                            )
                        is Loadable.Failure -> throw state.cause
                        is Loadable.Ready -> state.value
                    }
                val current =
                    snapshot.subscriptions[id]
                        ?: run {
                            snapshot.loadErrors[id]?.let { throw it }
                            return@withStateLock SubscriptionEditResult.Rejected(
                                SubscriptionFailureReason.SubscriptionMissingId,
                                listOf(id.toString()),
                            )
                        }
                when (val result = transform(current)) {
                    is SubscriptionEditResult.Rejected -> result
                    is SubscriptionEditResult.Success -> {
                        val next = result.value
                        require(next.id == id)
                        val changed = next != current
                        if (changed) saveLocked(next)
                        SubscriptionEditResult.Success(changed)
                    }
                }
            }
        }

    suspend fun delete(vararg subscriptionIds: Long): SubscriptionResult =
        withContext(Dispatchers.IO) {
            if (subscriptionIds.isEmpty()) return@withContext SubscriptionResult.Success()
            var result: SubscriptionResult = SubscriptionResult.Busy
            updateMutex.withStateLock {
                val deletion =
                    try {
                        SubscriptionPersistence.delete(subscriptionIds)
                    } catch (e: SubscriptionPersistence.DeleteException) {
                        LogUtils.e("Subscription deletion failed", e)
                        result =
                            SubscriptionResult.Failure(
                                reason =
                                    when (e.stage) {
                                        SubscriptionPersistence.DeleteStage.File ->
                                            SubscriptionResult.FailureReason.DeleteFile

                                        SubscriptionPersistence.DeleteStage.Database ->
                                            SubscriptionResult.FailureReason.DeleteData
                                    },
                                cause = e,
                            )
                        return@withStateLock
                    }
                if (deletion.count == 0) {
                    result = SubscriptionResult.Success()
                    return@withStateLock
                }
                val snapshot = snapshotFlow.value.value
                if (snapshot != null) {
                    snapshotFlow.value =
                        Loadable.Ready(
                            snapshot.copy(
                                subscriptions = snapshot.subscriptions - deletion.ids,
                                loadErrors = snapshot.loadErrors - deletion.ids,
                                updateErrors = snapshot.updateErrors - deletion.ids,
                            ),
                        )
                }
                if (667L in deletion.ids) {
                    // 用户明确删掉 667：清种子失败标记，不再重种。
                    seedFailureMarker().delete()
                }
                updateStates.value = updateStates.value - deletion.ids
                if (updateState.value.failedId in deletion.ids) {
                    updateState.value = UpdateState()
                }
                LogUtils.i("deleteSubscription", deletion.ids)
                result =
                    SubscriptionResult.Success(
                        kind = SubscriptionResult.SuccessKind.Deleted,
                        count = deletion.count,
                    )
            }
            result
        }

    suspend fun addOrModifyRemote(
        url: String,
        id: Long? = null,
        onStage: suspend (SubscriptionAddStage) -> Unit = {},
    ): SubscriptionResult =
        withContext(Dispatchers.IO) {
            var result: SubscriptionResult = SubscriptionResult.Busy
            val acquired = updateMutex.tryWithStateLock {
                val items = Db.subsItemDao.queryAll()
                if (items.any { it.updateUrl == url && it.id != id }) {
                    result =
                        SubscriptionResult.Failure(SubscriptionResult.FailureReason.DuplicateUrl)
                    return@tryWithStateLock
                }
                if (id != null) {
                    val item = items.firstOrNull { it.id == id }
                    if (item == null) {
                        result =
                            SubscriptionResult.Failure(
                                SubscriptionResult.FailureReason.NotFound,
                            )
                        return@tryWithStateLock
                    }
                    // 先下载校验新链接，通过后再写库：失败（下载不到、解析失败、
                    // 指到别的订阅）不覆盖旧 URL，旧的好链接丢不了。
                    onStage(SubscriptionAddStage.Downloading)
                    val subscription =
                        try {
                            fetchRemoteSubscription(
                                url,
                                "Subscription edit failed",
                                onParsing = { onStage(SubscriptionAddStage.Parsing) },
                            ) {
                                RawSubscriptionParser.parse(it)
                            }
                        } catch (e: SubscriptionException) {
                            val reason =
                                when (e.reason) {
                                    SubscriptionFailureReason.SubscriptionUpdateUrlRequestFailed ->
                                        SubscriptionResult.FailureReason.Download
                                    SubscriptionFailureReason.TextParseFailed ->
                                        SubscriptionResult.FailureReason.Parse
                                    else -> throw e
                                }
                            result =
                                SubscriptionResult.Failure(reason = reason, cause = e.cause)
                            return@tryWithStateLock
                        }
                    if (subscription.id != id) {
                        result =
                            SubscriptionResult.Failure(
                                reason = SubscriptionResult.FailureReason.IdMismatch,
                            )
                        return@tryWithStateLock
                    }
                    Db.subsItemDao.update(item.copy(updateUrl = url))
                    // The download above already proved the new link and
                    // fetched its content: save a newer version right away
                    // so the page's follow-up refresh is only a re-check.
                    // If that second download fails, the new link and its
                    // content are already in place instead of the old link
                    // being lost with nothing to show for it.
                    val currentVersion =
                        snapshotFlow.value.value?.subscriptions?.get(id)?.version
                    if (currentVersion == null || subscription.version > currentVersion) {
                        runCatching { saveLocked(subscription) }
                            .onFailure {
                                LogUtils.e("Subscription edit save failed subsId=$id", it)
                            }
                    }
                    result = SubscriptionResult.Success(SubscriptionResult.SuccessKind.Modified)
                    return@tryWithStateLock
                }
                onStage(SubscriptionAddStage.Downloading)
                val subscription =
                    try {
                        fetchRemoteSubscription(
                            url,
                            "Subscription add failed",
                            onParsing = { onStage(SubscriptionAddStage.Parsing) },
                        ) {
                            RawSubscriptionParser.parse(it)
                        }
                    } catch (e: SubscriptionException) {
                        val reason =
                            when (e.reason) {
                                SubscriptionFailureReason.SubscriptionUpdateUrlRequestFailed ->
                                    SubscriptionResult.FailureReason.Download
                                SubscriptionFailureReason.TextParseFailed ->
                                    SubscriptionResult.FailureReason.Parse
                                else -> throw e
                            }
                        result = SubscriptionResult.Failure(reason = reason, cause = e.cause)
                        return@tryWithStateLock
                    }
                onStage(SubscriptionAddStage.Checking)
                if (items.any { it.id == subscription.id }) {
                    result =
                        SubscriptionResult.Failure(SubscriptionResult.FailureReason.AlreadyExists)
                    return@tryWithStateLock
                }
                if (!SubscriptionIds.isRemote(subscription.id)) {
                    result =
                        SubscriptionResult.Failure(
                            reason = SubscriptionResult.FailureReason.InvalidId,
                            detail = subscription.id.toString(),
                        )
                    return@tryWithStateLock
                }
                val newItem =
                    SubsItem(
                        id = subscription.id,
                        updateUrl = url,
                        // 667 重加时 order 回 1，回到最上面。
                        order =
                            if (subscription.id == 667L) 1
                            else if (items.isEmpty()) 1
                            else items.maxOf { it.order } + 1,
                        // 新加的订阅加完就能用：内置 667 种子时就是启用状态，新加的不能一生下来就关着，
                        // 否则跳广告页整页灰掉、规则全不可用，用户还得自己去找“使用”开关。
                        enable = true,
                    )
                onStage(SubscriptionAddStage.Saving)
                try {
                    withContext(NonCancellable) {
                        saveLocked(subscription, newItem, insertItem = true)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogUtils.e("Subscription save failed", e)
                    result =
                        SubscriptionResult.Failure(
                            reason = SubscriptionResult.FailureReason.Save,
                            cause = e,
                        )
                    return@tryWithStateLock
                }
                // 一次只能开一个：新订阅已启用，把其余开着的远程订阅关掉。
                // 放保存成功之后，保存失败时不动旧状态。已在 updateMutex 锁里，直接调 DAO，
                // 不能再调 disableOtherRemoteSubscriptions（它自己又加锁，会死锁）。
                items.filter { it.enable && !it.isLocal }
                    .forEach { Db.subsItemDao.updateEnable(it.id, false) }
                reconcileAggregateUpdateState()
                result = SubscriptionResult.Success(SubscriptionResult.SuccessKind.Added)
            }
            if (!acquired) return@withContext SubscriptionResult.Busy
            result
        }

    /**
     * 刷新订阅：id 非空只刷该条；enabledOnly 只刷启用的
     * （后台更新用，停用订阅不查、不计入成功/失败计数，
     * 免得停用条失败触发后台重试）；默认全体（前台手动
     * 刷新）。仓库未加载完（Loading）直接回 Busy。
     */
    suspend fun refresh(
        id: Long? = null,
        enabledOnly: Boolean = false,
    ): SubscriptionResult =
        withContext(Dispatchers.IO) {
            if (snapshotFlow.value is Loadable.Loading) {
                return@withContext SubscriptionResult.Busy
            }
            // 种子失败后点重试（failedId=667 但条目还不存在）：
            // 先再种一次，种上了下面的正常刷新照常走。
            if (id == 667L && seedFailureMarker().exists() &&
                Db.subsItemDao.queryAll().none { it.id == 667L }
            ) {
                ensureEmbeddedSubscription(isFirstInstall = false)
            }
            var result: SubscriptionResult = SubscriptionResult.Busy
            val acquired = updateMutex.tryWithStateLock {
                refreshing.value = true
                try {
                    val items =
                        try {
                            Db.subsItemDao.queryAll().filter {
                                (id == null || it.id == id) &&
                                    (!enabledOnly || it.enable)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (snapshotFlow.value !is Loadable.Ready) {
                                snapshotFlow.value = Loadable.Failure(e)
                            }
                            throw e
                        }
                    val currentSnapshot = snapshotFlow.value.value
                    val missingItems =
                        if (currentSnapshot == null) {
                            items
                        } else {
                            items.filter { item -> item.id !in currentSnapshot.subscriptions }
                        }
                    val snapshot =
                        refreshRawSubscriptions(
                            items = missingItems,
                            previous = currentSnapshot ?: SubscriptionSnapshot(),
                        )
                    val entries = items.map { item ->
                        UpdateEntry(item, snapshot.subscriptions[item.id])
                    }
                    val remoteEntries = entries.filter { !it.subsItem.isLocal }
                    // Only the subscriptions actually being refreshed show
                    // Updating, and the page-top aggregate only moves when
                    // an enabled subscription is among them.
                    remoteEntries.forEach { entry ->
                        setUpdateState(
                            entry.subsItem.id,
                            (updateStates.value[entry.subsItem.id] ?: UpdateState()).copy(
                                status = UpdateStatus.Updating,
                                failure = UpdateFailure.None,
                                failedCount = 0,
                                failedId = null,
                            ),
                        )
                    }
                    if (remoteEntries.any { it.subsItem.enable }) {
                        updateState.value = updateState.value.copy(
                            status = UpdateStatus.Updating,
                            failure = UpdateFailure.None,
                            failedCount = 0,
                            failedId = null,
                        )
                    }
                    if (remoteEntries.isNotEmpty() && !isNetworkRequestAllowed()) {
                        val nowMillis = System.currentTimeMillis()
                        remoteEntries.forEach { entry ->
                            setUpdateState(
                                entry.subsItem.id,
                                UpdateState(
                                    status = UpdateStatus.Failure,
                                    atMillis = nowMillis,
                                    failedCount = 1,
                                    failure = UpdateFailure.Network,
                                ),
                            )
                        }
                        val failedEnabled =
                            remoteEntries.firstOrNull { it.subsItem.enable }
                        if (failedEnabled != null) {
                            updateState.value = UpdateState(
                                status = UpdateStatus.Failure,
                                atMillis = nowMillis,
                                failedCount = 1,
                                failure = UpdateFailure.Network,
                                failedId = failedEnabled.subsItem.id,
                            )
                        }
                        result =
                            SubscriptionResult.Failure(
                                SubscriptionResult.FailureReason.NetworkUnavailable,
                            )
                        return@tryWithStateLock
                    }
                    LogUtils.i("开始检测更新")
                    var successCount = 0
                    var checkedCount = 0
                    var latestVersion = 0
                    var addedApps = 0
                    var addedRules = 0
                    var diffKnown = true
                    var failureCount = 0
                    var lastFailure: Exception? = null
                    // Enabled-only tallies for the page-top aggregate; the
                    // totals above still describe the whole refresh result.
                    var enabledCheckedCount = 0
                    var enabledSyncedCount = 0
                    var enabledLatestVersion = 0
                    var enabledFailureCount = 0
                    var enabledLastFailure: Exception? = null
                    var enabledFailedId: Long? = null
                    remoteEntries
                        .forEach { entry ->
                            try {
                                val subscription = fetchUpdate(entry)
                                checkedCount++
                                if (entry.subsItem.enable) enabledCheckedCount++
                                if (subscription != null) {
                                    val old = entry.subscription
                                    if (old == null) {
                                        diffKnown = false
                                    } else {
                                        addedApps += subscription.apps.size - old.apps.size
                                        addedRules +=
                                            subscription.appGroups.size - old.appGroups.size
                                    }
                                    saveLocked(subscription)
                                    successCount++
                                    latestVersion =
                                        maxOf(latestVersion, subscription.version)
                                    if (entry.subsItem.enable) {
                                        enabledSyncedCount++
                                        enabledLatestVersion =
                                            maxOf(enabledLatestVersion, subscription.version)
                                    }
                                    setUpdateState(
                                        entry.subsItem.id,
                                        UpdateState(
                                            status = UpdateStatus.Success,
                                            atMillis = System.currentTimeMillis(),
                                            version = subscription.version,
                                            synced = true,
                                        ),
                                    )
                                } else {
                                    clearUpdateError(entry.subsItem.id)
                                    entry.subscription?.let {
                                        latestVersion = maxOf(latestVersion, it.version)
                                        if (entry.subsItem.enable) {
                                            enabledLatestVersion =
                                                maxOf(enabledLatestVersion, it.version)
                                        }
                                    }
                                    setUpdateState(
                                        entry.subsItem.id,
                                        UpdateState(
                                            status = UpdateStatus.Success,
                                            atMillis = System.currentTimeMillis(),
                                            version = entry.subscription?.version ?: 0,
                                            synced = false,
                                        ),
                                    )
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failureCount++
                                lastFailure = e
                                if (entry.subsItem.enable) {
                                    enabledFailureCount++
                                    enabledLastFailure = e
                                    if (enabledFailedId == null) {
                                        enabledFailedId = entry.subsItem.id
                                    }
                                }
                                setUpdateState(
                                    entry.subsItem.id,
                                    UpdateState(
                                        status = UpdateStatus.Failure,
                                        atMillis = System.currentTimeMillis(),
                                        failedCount = 1,
                                        failure = updateFailureOf(e),
                                    ),
                                )
                                setUpdateError(entry.subsItem.id, e)
                                val operation =
                                    "Subscription update failed subsId=${entry.subsItem.id}"
                                val failure = e as? SubscriptionException
                                when (failure?.reason) {
                                    SubscriptionFailureReason.SubscriptionUpdateUrlRequestFailed,
                                    SubscriptionFailureReason.TextParseFailed -> Unit
                                    SubscriptionFailureReason.SubscriptionUpdatedIdMismatch ->
                                        LogUtils.w(
                                            "$operation: ${failure.reason} ${failure.arguments}",
                                        )
                                    else -> LogUtils.e(operation, e)
                                }
                            }
                        }
                    val nowMillis = System.currentTimeMillis()
                    if (enabledCheckedCount > 0) {
                        SettingsRepository.updateSettings {
                            it.copy(lastSubsUpdateSuccessAt = nowMillis)
                        }
                    }
                    // No enabled subscription was refreshed: leave the
                    // page-top aggregate exactly as it was.
                    if (remoteEntries.any { it.subsItem.enable }) {
                        updateState.value =
                            when {
                                enabledFailureCount > 0 && enabledCheckedCount == 0 ->
                                    UpdateState(
                                        status = UpdateStatus.Failure,
                                        atMillis = nowMillis,
                                        failedCount = enabledFailureCount,
                                        failure = updateFailureOf(enabledLastFailure),
                                        failedId = enabledFailedId,
                                    )
                                enabledCheckedCount > 0 ->
                                    UpdateState(
                                        status = UpdateStatus.Success,
                                        atMillis = nowMillis,
                                        version = enabledLatestVersion,
                                        synced = enabledSyncedCount > 0,
                                        failedCount = enabledFailureCount,
                                        failure =
                                            if (enabledFailureCount > 0) {
                                                updateFailureOf(enabledLastFailure)
                                            } else {
                                                UpdateFailure.None
                                            },
                                        failedId = enabledFailedId,
                                    )
                                else -> UpdateState()
                            }
                    }
                    result =
                        if (failureCount > 0 && successCount == 0 && checkedCount == 0) {
                            // Every candidate failed: say so, never
                            // report it as "no updates".
                            SubscriptionResult.Failure(
                                reason = SubscriptionResult.FailureReason.UpdateFailed,
                                cause = lastFailure,
                            )
                        } else {
                            SubscriptionResult.Success(
                                kind = SubscriptionResult.SuccessKind.Refreshed,
                                count = successCount,
                                failedCount = failureCount,
                                version = latestVersion,
                                addedApps =
                                    if (diffKnown && addedApps >= 0) addedApps else null,
                                addedRules =
                                    if (diffKnown && addedRules >= 0) addedRules else null,
                            )
                        }
                    LogUtils.i("结束检测更新")
                } finally {
                    // A cancelled refresh must not leave rows (or the page
                    // top) stuck on Updating forever.
                    if (updateStates.value.values.any {
                            it.status == UpdateStatus.Updating
                        }
                    ) {
                        updateStates.value =
                            updateStates.value.mapValues { (_, state) ->
                                if (state.status == UpdateStatus.Updating) {
                                    state.copy(status = UpdateStatus.Idle)
                                } else {
                                    state
                                }
                            }
                    }
                    if (updateState.value.status == UpdateStatus.Updating) {
                        updateState.value =
                            updateState.value.copy(status = UpdateStatus.Idle)
                    }
                    refreshing.value = false
                }
            }
            if (!acquired) return@withContext SubscriptionResult.Busy
            result
        }

    private suspend fun saveLocked(
        subscription: RawSubscription,
        newItem: SubsItem? = null,
        insertItem: Boolean = false,
    ) {
        val id = subscription.id
        val snapshot =
            snapshotFlow.value.value
                ?: refreshRawSubscriptions(
                    items = Db.subsItemDao.queryAll(),
                    previous = SubscriptionSnapshot(),
                )
        val nextSubscription = prepareSubscription(subscription, snapshot)
        SubscriptionPersistence.save(nextSubscription, newItem, insertItem)
        snapshotFlow.value =
            Loadable.Ready(
                snapshot.copy(
                    subscriptions =
                        snapshot.subscriptions.toMutableMap().apply {
                            set(id, nextSubscription)
                        },
                    loadErrors = snapshot.loadErrors.toMutableMap().apply { remove(id) },
                    updateErrors = snapshot.updateErrors.toMutableMap().apply { remove(id) },
                ),
            )
        LogUtils.i("更新订阅文件:id=$id,name=${nextSubscription.name}")
    }

    private fun prepareSubscription(
        subscription: RawSubscription,
        snapshot: SubscriptionSnapshot,
    ): RawSubscription =
        if (
            SubscriptionIds.isLocal(subscription.id) &&
                snapshot.subscriptions[subscription.id]?.version == subscription.version
        ) {
            subscription.copy(
                version = subscription.version + 1,
                apps =
                    subscription.apps
                        .filterIfNotAll { it.groups.isNotEmpty() }
                        .distinctByIfAny { it.id },
            )
        } else {
            subscription
        }

    private fun load(id: Long): RawSubscription {
        return files.load(id)
    }

    private fun refreshRawSubscriptions(
        items: List<SubsItem>,
        previous: SubscriptionSnapshot = snapshotFlow.value.value ?: SubscriptionSnapshot(),
        creationDefaults: SubscriptionDefaults? = null,
    ): SubscriptionSnapshot {
        val subscriptions = previous.subscriptions.toMutableMap()
        val errors = previous.loadErrors.toMutableMap()
        items.forEach { item ->
            try {
                // Only initialization may create absent built-in files. Existing bytes, including
                // Android recovery files and user names, always take precedence over defaults.
                val initialName =
                    when (item.id) {
                        SubscriptionIds.LOCAL -> creationDefaults?.localName
                        SubscriptionIds.LOCAL_HTTP -> creationDefaults?.memoryName
                        else -> null
                    }
                if (initialName != null && files.readBytes(item.id) == null) {
                    files.write(RawSubscription(item.id, initialName, 0))
                }
                subscriptions[item.id] = load(item.id)
                errors.remove(item.id)
            } catch (e: Exception) {
                errors[item.id] = e
            }
        }
        val nextSnapshot =
            previous.copy(
                subscriptions = subscriptions,
                loadErrors = errors,
            )
        snapshotFlow.value = Loadable.Ready(nextSnapshot)
        return nextSnapshot
    }

    suspend fun dismissUpdateError(id: Long, error: Exception) {
        updateMutex.withStateLock {
            if (snapshotFlow.value.value?.updateErrors?.get(id) === error) {
                clearUpdateError(id)
            }
        }
    }

    private fun clearUpdateError(id: Long) {
        val snapshot = snapshotFlow.value.value ?: return
        if (id !in snapshot.updateErrors) return
        snapshotFlow.value =
            Loadable.Ready(
                snapshot.copy(
                    updateErrors = snapshot.updateErrors.toMutableMap().apply { remove(id) },
                ),
            )
    }

    private fun setUpdateError(id: Long, error: Exception) {
        val snapshot = snapshotFlow.value.value ?: return
        snapshotFlow.value =
            Loadable.Ready(
                snapshot.copy(
                    updateErrors = snapshot.updateErrors.toMutableMap().apply { set(id, error) },
                ),
            )
    }

    private fun requireSnapshot(id: Long): SubscriptionSnapshot {
        return when (val state = snapshotFlow.value) {
            Loadable.Loading ->
                throw SubscriptionException(
                    SubscriptionFailureReason.SubscriptionNotLoadedId,
                    listOf(id.toString()),
                )

            is Loadable.Failure -> throw state.cause
            is Loadable.Ready -> state.value
        }
    }

    private fun requireSubscription(id: Long): RawSubscription {
        val snapshot = requireSnapshot(id)
        return snapshot.subscriptions[id]
            ?: throw (snapshot.loadErrors[id]
                ?: SubscriptionException(
                    SubscriptionFailureReason.SubscriptionMissingId,
                    listOf(id.toString()),
                ))
    }

    private fun updateFailureOf(error: Exception?): UpdateFailure =
        when ((error as? SubscriptionException)?.reason) {
            SubscriptionFailureReason.SubscriptionUpdateUrlRequestFailed ->
                UpdateFailure.Request
            SubscriptionFailureReason.TextParseFailed -> UpdateFailure.Parse
            else -> UpdateFailure.Other
        }

    /**
     * 667 订阅更新失败时按后备地址顺序依次尝试（自己的链接 + 4 个后备），全部失败才报错，
     * 这样主地址挂了也能更新。其它订阅只用自己的 updateUrl。
     * 用户把 667 改成自定义链接后后备链照常挂在后面（编辑入口的说明就是这么写的）：
     * 自定义链接先试，它挂了再依次试官方后备，拉回的仍是 id 667 且版本必须前进。
     */
    private suspend fun fetchUpdate(entry: UpdateEntry): RawSubscription? {
        val item = entry.subsItem
        val current = entry.subscription
        val itemUpdateUrl = item.updateUrl ?: return null
        if (!SubscriptionIds.isRemote(item.id)) return null
        val candidates =
            if (item.id == 667L) {
                (listOf(itemUpdateUrl) + subs667FallbackUrls).distinct()
            } else {
                listOf(itemUpdateUrl)
            }
        var lastError: Exception? = null
        var sawStale = false
        for (url in candidates) {
            try {
                return fetchUpdateFromUrl(item, current, url)
            } catch (e: CancellationException) {
                throw e
            } catch (e: StaleSubscriptionVersion) {
                // 主源镜像滞后（版本比本地还旧）：不算已是最新，
                // 继续试后备，后备可能已有新版。全部都旧才按
                // 无更新返回，不报错。
                sawStale = true
                LogUtils.w(
                    "Subscription source stale subsId=${item.id} url=$url " +
                        "remote=${e.remoteVersion} current=${e.currentVersion}",
                )
            } catch (e: Exception) {
                lastError = e
                LogUtils.w("Subscription update fallback subsId=${item.id} url=$url: ${e.message}")
            }
        }
        if (sawStale && lastError == null) return null
        throw lastError
            ?: SubscriptionException(SubscriptionFailureReason.SubscriptionUpdateUrlRequestFailed)
    }

    private suspend fun fetchUpdateFromUrl(
        item: SubsItem,
        current: RawSubscription?,
        updateUrl: String,
    ): RawSubscription? {
        val checkUrl =
            current?.checkUpdateUrl?.let { check ->
                runCatching { URI(updateUrl).resolve(check).toString() }.getOrNull()
            }
        if (checkUrl != null) {
            val operation = "Subscription version check failed subsId=${item.id}"
            try {
                val version =
                    fetchRemoteSubscription(checkUrl, operation) {
                        SubscriptionJson.json.decodeFromJson5String<SubsVersion>(it)
                    }
                if (version.id == current.id) {
                    when (
                        subscriptionVersionDecision(
                            current.version, version.version,
                        )
                    ) {
                        SubscriptionVersionDecision.EQUAL -> return null
                        SubscriptionVersionDecision.STALE -> throw
                            StaleSubscriptionVersion(
                                version.version, current.version,
                            )
                        SubscriptionVersionDecision.NEWER -> Unit
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: StaleSubscriptionVersion) {
                throw e
            } catch (_: SubscriptionException) {
                // A failed version check falls back to fetching the full subscription.
            } catch (e: Exception) {
                LogUtils.e(operation, e)
            }
        }
        val subscription =
            fetchRemoteSubscription(updateUrl, "Subscription update failed subsId=${item.id}") {
                RawSubscriptionParser.parse(it)
            }
        if (subscription.id != item.id) {
            throw SubscriptionException(
                SubscriptionFailureReason.SubscriptionUpdatedIdMismatch,
                listOf(subscription.id.toString(), item.id.toString()),
            )
        }
        if (current != null) {
            when (
                subscriptionVersionDecision(
                    current.version, subscription.version,
                )
            ) {
                SubscriptionVersionDecision.EQUAL -> {
                    LogUtils.i(
                        "Subscription version did not advance: ${item.id}",
                        "${current.version} -> ${subscription.version}",
                    )
                    return null
                }
                SubscriptionVersionDecision.STALE -> throw
                    StaleSubscriptionVersion(
                        subscription.version, current.version,
                    )
                SubscriptionVersionDecision.NEWER -> Unit
            }
        }
        return subscription
    }
}

private data class UpdateEntry(val subsItem: SubsItem, val subscription: RawSubscription?)

/** 远端源版本比本地还旧（镜像滞后）：换下一个后备源试。 */
private class StaleSubscriptionVersion(
    val remoteVersion: Int,
    val currentVersion: Int,
) : Exception("stale subscription version $remoteVersion < $currentVersion")

private suspend fun <T> fetchRemoteSubscription(
    url: String,
    operation: String,
    onParsing: suspend () -> Unit = {},
    @CallSite loc: String = "",
    parse: (String) -> T,
): T {
    val text =
        try {
            NetworkClients.client.get(url) { expectSuccess = true }.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logNetworkFailure(operation, e, loc = loc)
            throw SubscriptionException(
                SubscriptionFailureReason.SubscriptionUpdateUrlRequestFailed,
                cause = e,
            )
        }
    onParsing()
    return try {
        parse(text)
    } catch (e: Exception) {
        val detail =
            when (e) {
                is SubscriptionParseException -> "path=${e.path} ${logText(e.detail)}"
                is Json5ParseException,
                is SerializationException -> "invalid response"
                else -> throw e
            }
        LogUtils.w("$operation: $detail", loc = loc)
        throw SubscriptionException(SubscriptionFailureReason.TextParseFailed, cause = e)
    }
}

@Serializable private data class SubsVersion(val id: Long, val version: Int)

private fun <T> List<T>.filterIfNotAll(predicate: (T) -> Boolean): List<T> =
    if (all(predicate)) this else filter(predicate)

private fun <T, K> List<T>.distinctByIfAny(selector: (T) -> K): List<T> =
    distinctBy(selector).let { if (it.size == size) this else it }

enum class SubscriptionAddStage {
    Downloading,
    Parsing,
    Checking,
    Saving,
}
