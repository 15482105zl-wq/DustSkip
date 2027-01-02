package li.gkd.app.subscription

import li.gkd.app.state.Loadable
import li.gkd.db.SubscriptionConfigSnapshot
import li.gkd.db.SubscriptionIds

/**
 * Fallback failure state for the aggregate update-result dialog:
 * only an enabled, non-local subscription's failure may surface.
 * A disabled or local subscription's stale failure must never be
 * reported as the result of refreshing the enabled ones.
 */
fun subscriptionFallbackFailureState(
    updateStates: Map<Long, SubscriptionRepository.UpdateState>,
    enabledIds: Set<Long>,
): SubscriptionRepository.UpdateState? =
    enabledIds.asSequence()
        .filter { !SubscriptionIds.isLocal(it) }
        .firstNotNullOfOrNull { id ->
            updateStates[id]?.takeIf {
                it.failure != SubscriptionRepository.UpdateFailure.None
            }
        }

/**
 * Which time the home subscription line shows: this process's
 * last successful check, else the persisted last-success time
 * (so reopening the app still shows it), else the subscription's
 * own modification time.
 */
fun subscriptionDisplayMillis(
    memorySuccessAt: Long,
    persistedSuccessAt: Long,
    mtime: Long,
): Long =
    when {
        memorySuccessAt > 0L -> memorySuccessAt
        persistedSuccessAt > 0L -> persistedSuccessAt
        else -> mtime
    }
/**
 * Which check time one subscription card may show next to its update
 * time, or null to show the update time only. The card's own
 * in-memory success wins. The persisted last-success time is a
 * single global value written only when an enabled subscription was
 * checked successfully, so after a restart it may only stand in for
 * the enabled subscription's card, never for every card. A failed
 * check shows the failure, not an older check time.
 */
fun subscriptionCardCheckedMillis(
    state: SubscriptionRepository.UpdateState,
    persistedSuccessAt: Long,
    isEnabled: Boolean,
): Long? =
    when {
        state.status == SubscriptionRepository.UpdateStatus.Failure -> null
        state.status == SubscriptionRepository.UpdateStatus.Success &&
            state.atMillis > 0L -> state.atMillis
        isEnabled && persistedSuccessAt > 0L -> persistedSuccessAt
        else -> null
    }

/**
 * Whether the home subscription line's time is an update time (word
 * it as updated) rather than a check time (word it as checked). A
 * synced success is an update; with no check on record at all the
 * line falls back to the subscription's modification time, which is
 * when this version was obtained, so it is an update time too.
 */
fun subscriptionHomeTimeIsUpdateTime(
    state: SubscriptionRepository.UpdateState,
    memorySuccessAt: Long,
    persistedSuccessAt: Long,
): Boolean =
    (state.status == SubscriptionRepository.UpdateStatus.Success && state.synced) ||
        (memorySuccessAt <= 0L && persistedSuccessAt <= 0L)

/** Whether two instants fall on the same local day in [zone]. */
fun subscriptionTimeIsToday(
    atMillis: Long,
    nowMillis: Long,
    zone: java.time.ZoneId,
): Boolean =
    java.time.Instant.ofEpochMilli(atMillis).atZone(zone).toLocalDate() ==
        java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()


/**
 * Compact card time: today shows the clock only ("15:41"), another
 * day carries the date ("12-26 07:28"), so the subscription card's
 * update and check times fit on one line without wrapping.
 */
fun subscriptionCompactDayTime(
    atMillis: Long,
    nowMillis: Long,
    zone: java.time.ZoneId,
): String {
    val dateTime = java.time.Instant.ofEpochMilli(atMillis).atZone(zone)
    val pattern =
        if (subscriptionTimeIsToday(atMillis, nowMillis, zone)) "HH:mm"
        else "MM-dd HH:mm"
    return dateTime.format(java.time.format.DateTimeFormatter.ofPattern(pattern))
}

/** 远端版本相对本地的判定：更新/相同/更旧（镜像滞后）。 */
enum class SubscriptionVersionDecision { NEWER, EQUAL, STALE }

fun subscriptionVersionDecision(
    currentVersion: Int?,
    remoteVersion: Int,
): SubscriptionVersionDecision = when {
    currentVersion == null || remoteVersion > currentVersion ->
        SubscriptionVersionDecision.NEWER
    remoteVersion == currentVersion -> SubscriptionVersionDecision.EQUAL
    else -> SubscriptionVersionDecision.STALE
}

/**
 * 首页跳广告真状态：服务开着不等于在跳——规则匹配暂停、
 * 订阅还没加载完、加载失败、一条启用的订阅都没有时
 * 都不算已开启。Loading/Failure 时 subscriptionsState.value
 * 为 null，旧写法拿 null 判「没启用」恒假，加载中与
 * 加载失败都被计入已开启（假开启）。只有 Ready 且有
 * 启用的订阅才算 Enabled，计数与状态行共用这一份判定。
 */
enum class HomeSkipAdsStatus {
    Enabled, Paused, NoneEnabled, NoRules, LoadFailed, Loading, Disabled
}

fun homeSkipAdsStatus(
    serviceEnabled: Boolean,
    enableMatch: Boolean,
    subscriptionsState: Loadable<*>,
    hasEnabledSubscription: Boolean,
    hasEnabledRules: Boolean = true,
): HomeSkipAdsStatus = when {
    !serviceEnabled -> HomeSkipAdsStatus.Disabled
    !enableMatch -> HomeSkipAdsStatus.Paused
    subscriptionsState is Loadable.Failure -> HomeSkipAdsStatus.LoadFailed
    subscriptionsState is Loadable.Loading -> HomeSkipAdsStatus.Loading
    !hasEnabledSubscription -> HomeSkipAdsStatus.NoneEnabled
    // 订阅开着但规则读不出来或一条规则都没有，实际没在跳，
    // 不能只看启用开关就报已开启。
    !hasEnabledRules -> HomeSkipAdsStatus.NoRules
    else -> HomeSkipAdsStatus.Enabled
}

/**
 * 启用的订阅里有没有真规则：条目开着不算，原始订阅要读得出来
 * 且应用规则或全局规则至少有一条。没启用任何订阅是另一回事，
 * 首页已有单独提示，这里只回答有没有规则在跳。
 */
enum class EnabledRuleScope { None, GlobalOnly, AppRules }

/**
 * 启用的订阅里真正在跳的是哪一层：应用类别全关时全局开屏
 * 规则仍会跳（全局组不受类别开关控制），首页必须如实写
 * “仅全局”，不能报全开。类别/组开关按配置快照判定，
 * 快照没到时按订阅自带默认值判定。
 */
fun enabledSubscriptionRuleScope(
    enabledIds: Collection<Long>,
    subscriptions: Map<Long, RawSubscription>,
    config: SubscriptionConfigSnapshot? = null,
): EnabledRuleScope {
    var globalOnly = false
    for (id in enabledIds) {
        val raw = subscriptions[id] ?: continue
        val categoryConfigs = config?.categoryConfigs
            ?.filter { it.subsId == id }
            ?.associateBy { it.categoryKey }
            .orEmpty()
        val appGroupConfigs = config?.appGroupConfigs
            ?.filter { it.subsId == id }
            ?.associateBy { it.appId to it.groupKey }
            .orEmpty()
        val appRulesOn = raw.apps.any { app ->
            app.groups.any { group ->
                val category = raw.getCategory(group.name)
                appGroupConfigs[app.id to group.key]?.enable
                    ?: categoryConfigs[category?.key]?.enable
                    ?: category?.enable
                    ?: group.enable
                    ?: true
            }
        }
        if (appRulesOn) return EnabledRuleScope.AppRules
        val globalConfigs = config?.globalGroupConfigs
            ?.filter { it.subsId == id }
            ?.associateBy { it.groupKey }
            .orEmpty()
        if (raw.globalGroups.any { group ->
                globalConfigs[group.key]?.enable
                    ?: group.enable ?: true
            }
        ) {
            globalOnly = true
        }
    }
    return if (globalOnly) {
        EnabledRuleScope.GlobalOnly
    } else {
        EnabledRuleScope.None
    }
}

fun enabledSubscriptionHasRules(
    enabledIds: Collection<Long>,
    subscriptions: Map<Long, RawSubscription>,
    config: SubscriptionConfigSnapshot? = null,
): Boolean =
    enabledSubscriptionRuleScope(enabledIds, subscriptions, config) !=
        EnabledRuleScope.None

/**
 * 后台更新失败是否让 WorkManager 退避重试：整轮失败或
 * 一条都没查成且有失败时重试，最多 3 次（runAttemptCount
 * 从 0 数），之后等下一个周期，不无限重试耗电。Busy 分
 * 两种：前台正在更新（snapshotLoading=false）不重试，
 * 那一轮会把活干完；仓库还没加载完（snapshotLoading=true，
 * refresh 直接回 Busy、什么都没查）必须重试，否则这一
 * 周期白丢、要等下一个周期。部分成功不重试，失败已
 * 留痕在更新状态与日志里，下个周期再查。后台只刷启用
 * 的订阅（refresh(enabledOnly=true)），result 的成功/失败
 * 计数即启用口径，停用订阅失败不触发重试。
 */
fun subscriptionBackgroundShouldRetry(
    result: SubscriptionResult,
    runAttemptCount: Int,
    snapshotLoading: Boolean = false,
): Boolean {
    if (runAttemptCount >= 3) return false
    return when (result) {
        is SubscriptionResult.Failure -> true
        is SubscriptionResult.Success ->
            result.failedCount > 0 && result.count == 0
        SubscriptionResult.Busy -> snapshotLoading
    }
}
