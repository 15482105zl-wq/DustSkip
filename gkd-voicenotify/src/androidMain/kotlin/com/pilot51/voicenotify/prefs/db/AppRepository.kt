/*
 * Copyright 2011-2025 Mark Injerd
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.pilot51.voicenotify.prefs.db

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PackageManager.NameNotFoundException
import android.os.Build
import android.util.Log
import android.widget.Toast
import com.pilot51.voicenotify.R
import com.pilot51.voicenotify.VNApplication.Companion.appContext
import com.pilot51.voicenotify.prefs.DataStoreManager.getPrefStateFlow
import com.pilot51.voicenotify.prefs.DataStoreManager.setPref
import com.pilot51.voicenotify.prefs.PreferenceHelper.DEFAULT_APP_DEFAULT_ENABLE
import com.pilot51.voicenotify.prefs.PreferenceHelper.KEY_APP_DEFAULT_ENABLE
import com.pilot51.voicenotify.prefs.db.AppDatabase.Companion.appDaoFlow
import com.pilot51.voicenotify.prefs.db.AppDatabase.Companion.db
import com.pilot51.voicenotify.prefs.db.AppRepository.appDefaultEnable
import com.pilot51.voicenotify.withTimeoutInterruptible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
object AppRepository {
	private val TAG = AppRepository::class.simpleName
	private val ioScope = CoroutineScope(Dispatchers.IO)
	private val _appDefaultEnable = getPrefStateFlow(KEY_APP_DEFAULT_ENABLE, DEFAULT_APP_DEFAULT_ENABLE)
	/** The default enabled value for new apps. */
	private var appDefaultEnable
		get() = _appDefaultEnable.value
		set(value) {
			setPref(KEY_APP_DEFAULT_ENABLE, value)
		}
	val appsFlow = appDaoFlow.flatMapLatest { it.getAllFlow() }
	val isUpdating = MutableStateFlow(false)

	/**
	 * Updates the app list from the system.
	 *
	 * Modified for DustSkip: some OEM ROMs (vivo) gate the full app list behind
	 * the GET_INSTALLED_APPS runtime permission; without it
	 * getInstalledApplications only returns this app and the list looks empty.
	 * Merge the same fallbacks the skip-ads side uses (installed packages plus
	 * launcher/view intent queries) so the list still fills in, and only prune
	 * uninstalled apps when the permission is granted, so a restricted query
	 * never deletes saved enable/ignore states.
	 */
	fun updateAppsList() {
		if (isUpdating.value) return
		isUpdating.value = true
		CoroutineScope(Dispatchers.IO).launch {
			try {
				val apps = appsFlow.first()
				val packMan = appContext.packageManager
				val installedByPackage = LinkedHashMap<String, ApplicationInfo>()
				fun collect(infos: List<ApplicationInfo>) {
					infos.forEach { installedByPackage.putIfAbsent(it.packageName, it) }
				}
				try {
					withTimeoutInterruptible(10.seconds) {
						collect(
							if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
								packMan.getInstalledApplications(
									PackageManager.ApplicationInfoFlags.of(0L)
								)
							} else {
								@Suppress("DEPRECATION")
								packMan.getInstalledApplications(0)
							}
						)
						collect(
							packMan.getInstalledPackages(0).mapNotNull { it.applicationInfo }
						)
						for (action in listOf(Intent.ACTION_MAIN, Intent.ACTION_VIEW)) {
							collect(
								packMan.queryIntentActivities(
									Intent(action),
									PackageManager.MATCH_DISABLED_COMPONENTS
								).mapNotNull { resolve ->
									try {
										packMan.getApplicationInfo(
											resolve.activityInfo.packageName, 0
										)
									} catch (_: NameNotFoundException) {
										null
									}
								}
							)
						}
					}
				} catch (_: TimeoutCancellationException) {
					Log.e(TAG, "Timed out fetching list of installed apps")
					return@launch
				}
				val installedApps = installedByPackage.values.toList()
				Log.i(TAG, "updateAppsList found ${installedApps.size} apps")

				// Remove uninstalled, only when the full list is visible;
				// a restricted query must not wipe saved states.
				val canSeeAllApps = appContext.checkSelfPermission(
					"com.android.permission.GET_INSTALLED_APPS"
				) == PackageManager.PERMISSION_GRANTED
				if (canSeeAllApps) {
					apps.forEach { app ->
						if (installedApps.none { it.packageName == app.packageName }) {
							delete(app)
						}
					}
				}

				// Add new
				for (appInfo in installedApps) {
					if (apps.any { it.packageName == appInfo.packageName }) {
						continue
					}
					val label = try {
						withTimeoutInterruptible(1.seconds) {
							appInfo.loadLabel(packMan)
						}.toString()
					} catch (_: TimeoutCancellationException) {
						Log.e(TAG, "Timed out fetching app label for package ${appInfo.packageName}")
						continue
					}
					val app = App(
						packageName = appInfo.packageName,
						label = label,
						isEnabled = appDefaultEnable
					)
					addOrUpdate(app)
				}
			} finally {
				isUpdating.value = false
			}
		}
	}

	/**
	 * @param pkg Package name used to find [App] in current list or create a new one from system.
	 * @return Found or created [App], otherwise `null` if app not found on system.
	 */
	suspend fun findOrAddApp(pkg: String): App? {
		val apps = appsFlow.first()
		apps.find { it.packageName == pkg }?.let {
			return it
		}
		val appLabel = try {
			withTimeoutInterruptible(2.seconds) {
				val packMan = appContext.packageManager
				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
					packMan.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0L))
				} else {
					packMan.getApplicationInfo(pkg, 0)
				}.run {
					loadLabel(packMan).toString()
				}
			}
		} catch (_: NameNotFoundException) {
			Log.w(TAG, "App not found for package $pkg")
			return null
		} catch (_: TimeoutCancellationException) {
			Log.e(TAG, "Timed out fetching app info/label for package $pkg")
			return null
		}
		return App(
			packageName = pkg,
			label = appLabel,
			isEnabled = appDefaultEnable
		).also {
			addOrUpdate(it)
		}
	}

	/** Inserts or updates [app] in database. */
	private fun addOrUpdate(app: App) {
		ioScope.launch {
			db.appDao.upsert(app)
		}
	}

	/** Removes [app] from the database. */
	private fun delete(app: App) {
		ioScope.launch {
			db.appDao.delete(app)
		}
	}

	/**
	 * @return A flow of the enabled state of [app] in the database,
	 * useful in case [App.isEnabled] is stale.
	 */
	fun isEnabledFlow(app: App) = appDaoFlow.flatMapLatest { it.isEnabled(app.packageName) }

	/**
	 * Sets the enabled state of all apps as well as [appDefaultEnable].
	 * @param enable `true` to enable all apps, `false` to ignore all apps.
	 */
	fun massIgnore(enable: Boolean) {
		appDefaultEnable = enable
		ioScope.launch {
			db.appDao.updateAllEnable(enable)
		}
	}

	fun toggleIgnore(app: App) {
		ioScope.launch {
			db.appDao.toggleEnable(app.packageName)
			val enabled = isEnabledFlow(app).first()
			launch(Dispatchers.Main) {
				Toast.makeText(
					appContext,
					appContext.getString(
						if (enabled) R.string.app_is_not_ignored else R.string.app_is_ignored,
						app.label
					),
					Toast.LENGTH_SHORT
				).show()
			}
		}
	}
}
