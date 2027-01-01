package li.gkd.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import li.gkd.app.calldnd.CallDndController
import li.gkd.app.service.StatusService
import li.gkd.app.service.fixRestartAutomatorService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                fixRestartAutomatorService()
                StatusService.autoStart()
                CallDndController.onBoot()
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
