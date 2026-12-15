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
package com.pilot51.voicenotify

import android.app.Application
import android.content.Context
import java.io.File

class VNApplication : Application() {
	// Modified for DustSkip: no resident logcat-to-file thread. It ran for the
	// whole process lifetime with no stop path; the debug log viewer simply
	// shows whatever file is already there, if any.
	override fun onCreate() {
		super.onCreate()
		appContext = applicationContext
	}

	companion object {
		private const val LOG_FILE_NAME = "debug.log"
		lateinit var appContext: Context
		val logFile get() = appContext.getExternalFilesDir(null)?.let { File(it, LOG_FILE_NAME) }
	}
}
