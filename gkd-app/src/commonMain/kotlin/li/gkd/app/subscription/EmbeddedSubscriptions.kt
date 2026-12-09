package li.gkd.app.subscription

/**
 * 内嵌订阅快照的平台读取（expect）。
 * Android 从 APK 资产里读 subscriptions/667.json5；Desktop 无内嵌订阅，返回 null。
 */
expect fun loadEmbeddedSubscriptionText(): String?
