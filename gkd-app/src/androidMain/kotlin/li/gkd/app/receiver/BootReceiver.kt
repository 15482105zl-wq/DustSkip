package li.gkd.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.service.StatusService
import li.gkd.app.service.fixRestartAutomatorService

class BootReceiver : BroadcastReceiver() {
    private companion object {
        const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                // 三步各自兜底：一步抛错不能连累后面两步，
                // 尤其来电免打扰的开机恢复不能被自动化重启
                // 或状态服务的异常吞掉（闹钟没了、限制还在）。
                try {
                    fixRestartAutomatorService()
                } catch (e: Exception) {
                    // 自动化重启失败不挡状态服务与来电恢复，
                    // 但留日志，事后能查是哪一步没起来。
                    Log.w(TAG, "fixRestartAutomatorService failed", e)
                }
                try {
                    StatusService.autoStart()
                } catch (e: Exception) {
                    // 状态服务起不来不挡来电恢复，留日志留痕。
                    Log.w(TAG, "StatusService.autoStart failed", e)
                }
                try {
                    CallDndController.onBoot()
                } catch (e: Exception) {
                    // 来电恢复失败也不能让广播接收器崩掉；
                    // 下次打开应用 initialize 还会再对账。
                    // 留日志：闹钟/限制没恢复时能查到根源。
                    Log.w(TAG, "CallDndController.onBoot failed", e)
                }
            }
            // App updated: the auto-off alarm and ongoing
            // reminder may have been cancelled by the update;
            // re-arm/restore from the persisted snapshot now
            // instead of waiting for the user to open the app.
            Intent.ACTION_MY_PACKAGE_REPLACED ->
                CallDndController.onPackageReplaced()
        }
    }
}
