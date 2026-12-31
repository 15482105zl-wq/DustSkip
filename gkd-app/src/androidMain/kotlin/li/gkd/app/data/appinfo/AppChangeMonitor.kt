package li.gkd.app.data.appinfo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.os.UserHandle
import androidx.core.content.ContextCompat
import li.gkd.app.app

/**
 * Running-process package-change callbacks: a dynamically
 * registered receiver plus LauncherApps.Callback as a second
 * path (some devices miss ACTION_PACKAGE_ADDED). One install
 * or update therefore arrives through several paths at once;
 * listeners that act on installs de-duplicate themselves.
 * This only works while our process is alive — nothing here
 * wakes a dead process.
 */
object AppChangeMonitor {
    private val listeners =
        mutableListOf<(String, String) -> Unit>()
    private var registered = false

    @Synchronized
    fun register(onChanged: (String, String) -> Unit) {
        listeners += onChanged
        if (registered) return
        registered = true
        try {
            registerCallbacks()
        } catch (error: Exception) {
            registered = false
            throw error
        }
    }

    private fun registerCallbacks() {
        ContextCompat.registerReceiver(
            app,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    intent.data?.schemeSpecificPart?.let { packageName ->
                        notify(packageName, "broadcast:${intent.action}")
                    }
                }
            },
            IntentFilter().apply {
                arrayOf(
                        Intent.ACTION_PACKAGE_ADDED,
                        Intent.ACTION_PACKAGE_REPLACED,
                        Intent.ACTION_PACKAGE_REMOVED,
                    )
                    .forEach(::addAction)
                addDataScheme("package")
            },
            ContextCompat.RECEIVER_EXPORTED,
        )

        // 某些设备 ACTION_PACKAGE_ADDED 接收不到，使用 LauncherApps.Callback 作为补充。
        app.launcherApps.registerCallback(
            object : LauncherApps.Callback() {
                override fun onPackageAdded(packageName: String, user: UserHandle) {
                    notify(
                        packageName,
                        "LauncherApps.onPackageAdded(user=$user)",
                    )
                }

                override fun onPackageChanged(packageName: String, user: UserHandle) {
                    notify(
                        packageName,
                        "LauncherApps.onPackageChanged(user=$user)",
                    )
                }

                override fun onPackageRemoved(packageName: String, user: UserHandle) {
                    notify(
                        packageName,
                        "LauncherApps.onPackageRemoved(user=$user)",
                    )
                }

                override fun onPackagesAvailable(
                    packageNames: Array<String>,
                    user: UserHandle,
                    replacing: Boolean,
                ) = Unit

                override fun onPackagesUnavailable(
                    packageNames: Array<String>,
                    user: UserHandle,
                    replacing: Boolean,
                ) = Unit
            },
        )
    }

    private fun notify(packageName: String, source: String) {
        val current = synchronized(this) { listeners.toList() }
        for (listener in current) {
            // One listener failing must not starve the others.
            runCatching { listener(packageName, source) }
        }
    }
}
