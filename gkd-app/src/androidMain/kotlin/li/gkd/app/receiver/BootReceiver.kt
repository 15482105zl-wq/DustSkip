package li.gkd.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import li.gkd.app.appScope
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.logging.LogUtils
import li.gkd.app.notif.NotificationCatalog
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.priv.recoverPrivilege
import li.gkd.app.service.StatusService
import li.gkd.app.service.fixRestartAutomatorService
import li.gkd.app.ui.platform.requestVoiceNotifyRebind
import li.gkd.app.util.launchLogged
import priv.kit.ui.PrivilegeUi

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            fixRestartAutomatorService()
            requestVoiceNotifyRebind()
            StatusService.autoStart()
            CallDndController.onBoot()
            if (bootCheckStarted.compareAndSet(false, true)) {
                val appContext = context.applicationContext
                appScope.launchLogged(Dispatchers.IO) {
                    val adbWifiEnabled =
                        runCatching {
                                Settings.Global.getInt(
                                    appContext.contentResolver,
                                    "adb_wifi_enabled",
                                    -1,
                                )
                            }
                            .getOrNull()
                    val wifiConnected =
                        runCatching {
                                val connectivityManager =
                                    appContext.getSystemService(
                                        Context.CONNECTIVITY_SERVICE,
                                    ) as ConnectivityManager
                                val network = connectivityManager.activeNetwork
                                network != null &&
                                    connectivityManager
                                        .getNetworkCapabilities(network)
                                        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ==
                                        true
                            }
                            .getOrNull()
                    LogUtils.i(
                        "bootPrivilege desiredEnabled=" +
                            "${runCatching { PrivilegeUi.desiredEnabled.value }.getOrNull()}" +
                            " adbWifiEnabled=$adbWifiEnabled wifiConnected=$wifiConnected",
                    )
                    val recovered = recoverPrivilege()
                    LogUtils.i("bootPrivilege recoverPrivilegeNull=${recovered == null}")
                    delay(30.seconds)
                    if (privilegeContextFlow.value == null) {
                        NotificationCatalog.privilegeBootDisconnected().post()
                    }
                }
            }
        }
    }

    private companion object {
        val bootCheckStarted = AtomicBoolean(false)
    }
}
