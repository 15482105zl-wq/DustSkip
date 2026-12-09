package li.gkd.app.subscription

import li.gkd.app.app

actual fun loadEmbeddedSubscriptionText(): String? =
    runCatching {
        app.assets.open("subscriptions/667.json5").bufferedReader().use { it.readText() }
    }.getOrNull()
