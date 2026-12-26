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
