package li.gkd.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.logging.LogUtils
import li.gkd.app.notif.NotificationCatalog
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.service.StatusService
import li.gkd.app.service.fixRestartAutomatorService
import li.gkd.app.ui.platform.requestVoiceNotifyRebind
import priv.kit.ui.PrivilegeUi

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            fixRestartAutomatorService()
            val appContext = context.applicationContext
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
                                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                    }
                    .getOrNull()
            LogUtils.i(
                "bootPrivilege desiredEnabled=" +
                    "${runCatching { PrivilegeUi.desiredEnabled.value }.getOrNull()}" +
                    " adbWifiEnabled=$adbWifiEnabled wifiConnected=$wifiConnected",
            )
            requestVoiceNotifyRebind()
            StatusService.autoStart()
            CallDndController.onBoot()
            WorkManager.getInstance(appContext)
                .enqueueUniqueWork(
                    BootPrivilegeCheckWorker.UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<BootPrivilegeCheckWorker>()
                        .setInitialDelay(30, TimeUnit.SECONDS)
                        .build(),
                )
        }
    }
}

class BootPrivilegeCheckWorker(
    context: Context,
    params: WorkerParameters,
) : Worker(context, params) {
    override fun doWork(): Result {
        if (privilegeContextFlow.value == null) {
            NotificationCatalog.privilegeBootDisconnected().post()
        }
        return Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "boot-privilege-check"
    }
}
