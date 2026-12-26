package li.gkd.app.subscription

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
}
