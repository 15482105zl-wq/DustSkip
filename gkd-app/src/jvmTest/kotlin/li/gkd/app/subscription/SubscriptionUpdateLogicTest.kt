package li.gkd.app.subscription

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import li.gkd.app.state.Loadable
import li.gkd.db.SubscriptionIds

class SubscriptionUpdateLogicTest {
    private fun failed() = SubscriptionRepository.UpdateState(
        status = SubscriptionRepository.UpdateStatus.Failure,
        failure = SubscriptionRepository.UpdateFailure.Network,
    )

    private fun ok() = SubscriptionRepository.UpdateState(
        status = SubscriptionRepository.UpdateStatus.Success,
    )

    @Test
    fun fallbackFailureOnlyFromEnabledRemoteSubscriptions() {
        val states = mapOf(
            667L to failed(),
            42L to failed(),
            SubscriptionIds.LOCAL to failed(),
            SubscriptionIds.LOCAL_HTTP to failed(),
        )
        // 42 and the local ones are not enabled: only 667 counts.
        assertEquals(
            states[667L],
            subscriptionFallbackFailureState(states, setOf(667L)),
        )
        // Nothing enabled: no fallback failure at all.
        assertNull(subscriptionFallbackFailureState(states, emptySet()))
        // Local subscriptions never surface, even when enabled.
        assertNull(
            subscriptionFallbackFailureState(
                states,
                setOf(SubscriptionIds.LOCAL, SubscriptionIds.LOCAL_HTTP),
            ),
        )
        // An enabled subscription without a failure is skipped.
        assertNull(
            subscriptionFallbackFailureState(
                mapOf(667L to ok()),
                setOf(667L),
            ),
        )
    }

    @Test
    fun displayMillisPrefersMemoryThenPersistedThenMtime() {
        assertEquals(
            300L,
            subscriptionDisplayMillis(
                memorySuccessAt = 300L,
                persistedSuccessAt = 200L,
                mtime = 100L,
            ),
        )
        // Reopened app: no in-memory success, persisted time shows.
        assertEquals(
            200L,
            subscriptionDisplayMillis(
                memorySuccessAt = 0L,
                persistedSuccessAt = 200L,
                mtime = 100L,
            ),
        )
        assertEquals(
            100L,
            subscriptionDisplayMillis(
                memorySuccessAt = 0L,
                persistedSuccessAt = 0L,
                mtime = 100L,
            ),
        )
    }

    private fun success(atMillis: Long, synced: Boolean = false) =
        SubscriptionRepository.UpdateState(
            status = SubscriptionRepository.UpdateStatus.Success,
            atMillis = atMillis,
            synced = synced,
        )

    @Test
    fun cardCheckedMillisUsesOwnSuccessFirst() {
        // This subscription's own check wins over the persisted time,
        // whether or not it is the enabled one.
        assertEquals(
            300L,
            subscriptionCardCheckedMillis(success(300L), 200L, isEnabled = true),
        )
        assertEquals(
            300L,
            subscriptionCardCheckedMillis(success(300L), 200L, isEnabled = false),
        )
    }

    @Test
    fun cardCheckedMillisAfterRestartOnlyForEnabled() {
        val idle = SubscriptionRepository.UpdateState()
        // Reopened app: the persisted global check time stands in only
        // for the enabled subscription it was written for.
        assertEquals(
            200L,
            subscriptionCardCheckedMillis(idle, 200L, isEnabled = true),
        )
        // A disabled card must not borrow that time; it shows only its
        // update time until it is checked itself.
        assertNull(
            subscriptionCardCheckedMillis(idle, 200L, isEnabled = false),
        )
    }

    @Test
    fun cardCheckedMillisNeverCheckedOrFailedShowsNothing() {
        val idle = SubscriptionRepository.UpdateState()
        assertNull(subscriptionCardCheckedMillis(idle, 0L, isEnabled = true))
        // A failed check shows the failure, never an older check time.
        assertNull(
            subscriptionCardCheckedMillis(failed(), 200L, isEnabled = true),
        )
    }

    @Test
    fun homeTimeWordingFollowsWhatTheTimeIs() {
        // Synced a new version: the time is an update time.
        assertEquals(
            true,
            subscriptionHomeTimeIsUpdateTime(success(300L, synced = true), 300L, 200L),
        )
        // Checked, no new version: a check time.
        assertEquals(
            false,
            subscriptionHomeTimeIsUpdateTime(success(300L), 300L, 200L),
        )
        // Reopened app with a persisted check: still a check time.
        assertEquals(
            false,
            subscriptionHomeTimeIsUpdateTime(
                SubscriptionRepository.UpdateState(),
                memorySuccessAt = 0L,
                persistedSuccessAt = 200L,
            ),
        )
        // No check on record: the line shows the version's obtained
        // time (mtime), so it must be worded as an update.
        assertEquals(
            true,
            subscriptionHomeTimeIsUpdateTime(
                SubscriptionRepository.UpdateState(),
                memorySuccessAt = 0L,
                persistedSuccessAt = 0L,
            ),
        )
    }

    @Test
    fun timeIsTodayUsesLocalDay() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        fun millis(day: Int, hour: Int, minute: Int): Long =
            java.time.ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, zone)
                .toInstant()
                .toEpochMilli()
        val now = millis(27, 12, 48)
        assertEquals(true, subscriptionTimeIsToday(millis(27, 0, 1), now, zone))
        assertEquals(false, subscriptionTimeIsToday(millis(26, 23, 59), now, zone))
        assertEquals(false, subscriptionTimeIsToday(millis(26, 7, 28), now, zone))
    }

    @Test
    fun compactDayTimeTodayClockOnlyOtherDayWithDate() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        fun millis(day: Int, hour: Int, minute: Int): Long =
            java.time.ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, zone)
                .toInstant()
                .toEpochMilli()
        val now = millis(27, 15, 44)
        // Checked today: clock only, so the card line stays one line.
        assertEquals(
            "15:41",
            subscriptionCompactDayTime(millis(27, 15, 41), now, zone),
        )
        assertEquals(
            "00:01",
            subscriptionCompactDayTime(millis(27, 0, 1), now, zone),
        )
        // Updated on another day: the date stays.
        assertEquals(
            "12-26 07:28",
            subscriptionCompactDayTime(millis(26, 7, 28), now, zone),
        )
        assertEquals(
            "12-25 13:19",
            subscriptionCompactDayTime(millis(25, 13, 19), now, zone),
        )
    }

    @Test
    fun versionDecisionStaleOnlyWhenRemoteOlder() {
        assertEquals(
            SubscriptionVersionDecision.NEWER,
            subscriptionVersionDecision(10, 11),
        )
        assertEquals(
            SubscriptionVersionDecision.EQUAL,
            subscriptionVersionDecision(10, 10),
        )
        // 主源镜像滞后版本更旧：试后备，不算已是最新。
        assertEquals(
            SubscriptionVersionDecision.STALE,
            subscriptionVersionDecision(10, 9),
        )
        assertEquals(
            SubscriptionVersionDecision.NEWER,
            subscriptionVersionDecision(null, 1),
        )
    }

    @Test
    fun homeSkipAdsOnlyEnabledWhenReadyWithEnabledSubscription() {
        fun status(
            service: Boolean = true,
            match: Boolean = true,
            state: Loadable<*>,
            hasEnabled: Boolean,
        ) = homeSkipAdsStatus(service, match, state, hasEnabled)

        // Ready 且有启用订阅才算已开启。
        assertEquals(
            HomeSkipAdsStatus.Enabled,
            status(state = Loadable.Ready(Unit), hasEnabled = true),
        )
        // 加载中/加载失败 value 为 null：旧写法恒真假开启，
        // 现在如实分开，不计入已开启。
        assertEquals(
            HomeSkipAdsStatus.Loading,
            status(state = Loadable.Loading, hasEnabled = false),
        )
        assertEquals(
            HomeSkipAdsStatus.LoadFailed,
            status(
                state = Loadable.Failure(RuntimeException("boom")),
                hasEnabled = false,
            ),
        )
        // Ready 但一条都没启用：没有规则在跳。
        assertEquals(
            HomeSkipAdsStatus.NoneEnabled,
            status(state = Loadable.Ready(Unit), hasEnabled = false),
        )
        // 规则匹配暂停优先于订阅状态。
        assertEquals(
            HomeSkipAdsStatus.Paused,
            status(
                match = false,
                state = Loadable.Ready(Unit),
                hasEnabled = true,
            ),
        )
        // 服务没开：不看订阅。
        assertEquals(
            HomeSkipAdsStatus.Disabled,
            status(
                service = false,
                state = Loadable.Ready(Unit),
                hasEnabled = true,
            ),
        )
        // 订阅开着但没规则：不假报已开启，与没启用分开报。
        assertEquals(
            HomeSkipAdsStatus.NoRules,
            homeSkipAdsStatus(
                serviceEnabled = true,
                enableMatch = true,
                subscriptionsState = Loadable.Ready(Unit),
                hasEnabledSubscription = true,
                hasEnabledRules = false,
            ),
        )
    }

    @Test
    fun enabledSubscriptionNeedsReadableRules() {
        val empty = RawSubscription(id = 667L, name = "667", version = 1)
        val withApp = RawSubscription(
            id = 667L,
            name = "667",
            version = 1,
            apps = listOf(RawSubscription.RawApp(id = "com.example", name = null)),
        )
        // 开着但原始订阅读不出来：没规则。
        assertEquals(false, enabledSubscriptionHasRules(listOf(667L), emptyMap()))
        // 开着但一条规则都没有：没规则。
        assertEquals(
            false,
            enabledSubscriptionHasRules(listOf(667L), mapOf(667L to empty)),
        )
        // 应用在但一条规则组都没有：没规则在跳，不假报。
        assertEquals(
            false,
            enabledSubscriptionHasRules(listOf(667L), mapOf(667L to withApp)),
        )
        // 没启用的订阅有规则也不算。
        assertEquals(
            false,
            enabledSubscriptionHasRules(emptyList(), mapOf(667L to withApp)),
        )
    }

    @Test
    fun backgroundRetryOnlyOnFailureUpToThreeAttempts() {
        val failure = SubscriptionResult.Failure(
            SubscriptionResult.FailureReason.UpdateFailed,
        )
        assertEquals(true, subscriptionBackgroundShouldRetry(failure, 0))
        assertEquals(true, subscriptionBackgroundShouldRetry(failure, 2))
        assertEquals(false, subscriptionBackgroundShouldRetry(failure, 3))
        assertEquals(
            false,
            subscriptionBackgroundShouldRetry(SubscriptionResult.Busy, 0),
        )
        // Loading 型 Busy：什么都没查，必须重试不丢周期；
        // 前台更新中的 Busy（非 Loading）不重试。
        assertEquals(
            true,
            subscriptionBackgroundShouldRetry(
                SubscriptionResult.Busy, 0, snapshotLoading = true,
            ),
        )
        assertEquals(
            true,
            subscriptionBackgroundShouldRetry(
                SubscriptionResult.Busy, 2, snapshotLoading = true,
            ),
        )
        assertEquals(
            false,
            subscriptionBackgroundShouldRetry(
                SubscriptionResult.Busy, 3, snapshotLoading = true,
            ),
        )
        assertEquals(
            false,
            subscriptionBackgroundShouldRetry(
                SubscriptionResult.Busy, 0, snapshotLoading = false,
            ),
        )
        assertEquals(
            true,
            subscriptionBackgroundShouldRetry(
                SubscriptionResult.Success(count = 0, failedCount = 1), 0,
            ),
        )
        // 部分成功不重试，下个周期再查。
        assertEquals(
            false,
            subscriptionBackgroundShouldRetry(
                SubscriptionResult.Success(count = 1, failedCount = 1), 0,
            ),
        )
        assertEquals(
            false,
            subscriptionBackgroundShouldRetry(
                SubscriptionResult.Success(count = 1), 0,
            ),
        )
    }
}
