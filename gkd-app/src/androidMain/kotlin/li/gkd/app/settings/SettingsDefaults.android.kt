package li.gkd.app.settings

import kotlinx.coroutines.flow.MutableStateFlow
import li.gkd.app.META
import li.gkd.app.util.DefaultBlockedApps

actual fun defaultSettings() =
    SettingsStore(
        actionToast = META.appName,
        customNotifTitle = META.appName,
    )

actual fun defaultBlockMatchAppList(): Set<String> = DefaultBlockedApps.query()

actual fun createTermsAcceptedFlow(storage: SettingsStorage): MutableStateFlow<Boolean> =
    MutableStateFlow(storage.read("terms_accepted.txt") == "true")
