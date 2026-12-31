package li.gkd.app.subscription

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
 * 后台更新失败是否让 WorkManager 退避重试：整轮失败或
 * 一条都没查成且有失败时重试，最多 3 次（runAttemptCount
 * 从 0 数），之后等下一个周期，不无限重试耗电。Busy 是
 * 前台正在更新，不重试。部分成功不重试，失败已留痕在
 * 更新状态与日志里，下个周期再查。
 */
fun subscriptionBackgroundShouldRetry(
    result: SubscriptionResult,
    runAttemptCount: Int,
): Boolean {
    if (runAttemptCount >= 3) return false
    return when (result) {
        is SubscriptionResult.Failure -> true
        is SubscriptionResult.Success ->
            result.failedCount > 0 && result.count == 0
        SubscriptionResult.Busy -> false
    }
}
