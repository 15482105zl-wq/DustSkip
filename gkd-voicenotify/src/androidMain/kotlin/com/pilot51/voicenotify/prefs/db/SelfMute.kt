/*
 * Copyright 2011-2025 Mark Injerd
 * 已修改：Modified for DustSkip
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

import android.util.Log
import com.pilot51.voicenotify.prefs.db.AppDatabase.Companion.db
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * DustSkip 专用：把指定包名以忽略（isEnabled=false）记进 VoiceNotify 的应用列表，
 * 让通知朗读跳过我们自己的通知。
 *
 * 只在库里还没有这条记录时才写：用户之后在 VoiceNotify 里手动改过的开关不会被覆盖。
 * 调用方（gkd-app）只传普通 String，不碰 Room 类型，这样 gkd-app 不需要 Room 依赖。
 */
object SelfMute {
	private val TAG = SelfMute::class.simpleName
	private val ioScope = CoroutineScope(Dispatchers.IO)

	fun muteAppIfAbsent(packageName: String, label: String) {
		ioScope.launch {
			try {
				val exists = AppRepository.appsFlow.first().any { it.packageName == packageName }
				if (!exists) {
					db.appDao.upsert(
						App(packageName = packageName, label = label, isEnabled = false)
					)
				}
			} catch (e: Exception) {
				Log.e(TAG, "muteAppIfAbsent failed", e)
			}
		}
	}
}
