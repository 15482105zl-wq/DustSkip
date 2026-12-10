package li.gkd.app.service

import li.gkd.app.settings.SettingsRepository
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.db.SubscriptionIds

suspend fun clearDebugSubscription() {
    // 调试服务已删，永远不在运行：按原来的条件，有 autoClearMemorySubs 就清掉残留的内存订阅。
    if (SettingsRepository.settings.value.autoClearMemorySubs) {
        SubscriptionRepository.delete(SubscriptionIds.LOCAL_HTTP)
    }
}
