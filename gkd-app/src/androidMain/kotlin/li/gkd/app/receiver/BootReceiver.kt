package li.gkd.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dustan.skipread.quiet.CarrierQuietController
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
            // A silenced component installed again (or updated)
            // re-silences itself when its switch is still on,
            // without waiting for a page refresh. Manifest-
            // registered, so this also wakes a dead process;
            // PACKAGE_ADDED/REPLACED are exempt from the implicit
            // broadcast ban. The controller ignores everything
            // that is not a wanted component.
            Intent.ACTION_PACKAGE_ADDED,
            Intent.ACTION_PACKAGE_REPLACED -> {
                val packageName = intent.data?.schemeSpecificPart
                if (!packageName.isNullOrBlank()) {
                    CarrierQuietController
                        .onPackageInstalled(packageName)
                }
            }
        }
    }
}
