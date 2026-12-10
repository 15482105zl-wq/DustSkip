package li.gkd.app.priv

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

private val PAIRING_CODE_REGEX = Regex("""\b(\d{6})\b""")
private val IP_ADDRESS_REGEX = Regex("""\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""")
private val PAIRING_KEYWORDS = listOf("配对", "pairing", "无线调试", "wireless debugging", "wireless adb")

/**
 * 截取系统无线调试配对码通知，把 6 位配对码交给 [PairingCodeAutofill]。
 *
 * 用户在系统里打开「使用配对码配对设备」后，系统会发一条带配对码、IP 和端口的通知
 * （设置或系统界面发的）；本服务只从这条通知的标题和正文里抠 6 位数，交给特权服务页
 * 自动填进配对框。截不到（有的手机系统不发这条通知、或者格式不一样）就什么都不做，
 * 配对框里照旧手输。
 *
 * 通知监听权限是按应用开的：引导页里给过通知使用权后，本服务由系统自动拉起，
 * 不用单独再开；没给权限时收不到通知，自动回落到手输。
 */
class PairingCodeListenerService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val packageName = sbn.packageName
        val isSystemSettingsNotification =
            packageName == "com.android.settings" ||
                packageName == "com.android.systemui" ||
                packageName.contains("settings", ignoreCase = true) ||
                packageName.contains("systemui", ignoreCase = true)
        if (!isSystemSettingsNotification) return
        val extras = sbn.notification?.extras ?: return
        val combined =
            listOf(
                extras.getCharSequence(Notification.EXTRA_TITLE),
                extras.getCharSequence(Notification.EXTRA_TEXT),
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
                extras.getCharSequence(Notification.EXTRA_SUB_TEXT),
            ).joinToString(" ") { it?.toString().orEmpty() }
        val code = PAIRING_CODE_REGEX.find(combined)?.groupValues?.getOrNull(1) ?: return
        val hasPairingSignal =
            IP_ADDRESS_REGEX.containsMatchIn(combined) ||
                PAIRING_KEYWORDS.any { combined.contains(it, ignoreCase = true) }
        if (!hasPairingSignal) return
        PairingCodeAutofill.capture(code)
    }
}
