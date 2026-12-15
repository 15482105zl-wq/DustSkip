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

import kotlinx.coroutines.flow.Flow

/** One app as seen by the host app catalog. */
data class ExternalApp(
	val packageName: String,
	val label: String
)

/**
 * Host-provided app catalog for the reading app list.
 *
 * Modified for DustSkip: this module cannot depend on the host module, so the
 * host injects its already-queried catalog (which has fallbacks for ROMs that
 * gate the full app list behind a runtime permission). Implementations must
 * wait for the first loaded snapshot instead of returning an empty list, and
 * return null when the catalog is unavailable or abnormal.
 */
interface AppSource {
	suspend fun loadApps(): List<ExternalApp>?

	/** Emits whenever the host catalog snapshot changes. */
	val changes: Flow<Unit>

	/** Ask the host to re-query its catalog now (e.g. permission just granted). */
	fun requestRefresh() {}
}

object AppSourceRegistry {
	@Volatile
	var source: AppSource? = null
		private set

	fun install(source: AppSource) {
		this.source = source
		AppRepository.onAppSourceInstalled(source)
	}
}
