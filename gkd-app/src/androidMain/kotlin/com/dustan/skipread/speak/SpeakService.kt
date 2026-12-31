package com.dustan.skipread.speak

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.provider.Telephony
import android.service.notification.StatusBarNotification
import android.util.Log
import java.util.Calendar
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.dustan.skipread.island.IslandController

/**
 * Listens for notifications and speaks the ones from apps the user selected.
 * The system binds this service after the user grants notification access,
 * and rebinds it after a reboot. Reading itself needs no foreground
 * service; only the optional 通知栏开关 notification is posted as this
 * service's foreground notification (specialUse), because the system
 * guarantees foreground notifications show in the shade while plain
 * ongoing ones get hidden on vivo. Switch off: never foreground.
 */
class SpeakService : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastAliveTouchAt = 0L
    private val pendingSummaries = mutableMapOf<String, Runnable>()

    /** 本实例连上时领到的代次；断开/重连都换新代次，
     *  旧代次排的岛通知/重绑回调到点直接作废不执行。 */
    @Volatile
    private var epoch = 0

    /** sbn.key 兜底与岛事件 key 同一份（见 SpeakEngine.notificationKeyOf）。 */
    private fun sbnKey(sbn: StatusBarNotification): String =
        SpeakEngine.notificationKeyOf(sbn.key, sbn.packageName, sbn.id)

    private var activeSessionsListener:
        MediaSessionManager.OnActiveSessionsChangedListener? = null

    override fun onCreate() {
        super.onCreate()
        // A fresh instance is not connected yet. If the old
        // instance left isRunning=true behind (update, rebind,
        // process restart), that residual must not block recovery
        // or make the circle claim reading is on.
        if (instance !== this) {
            isConnected = false
            _isRunning.value = false
        }
        instance = this
    }

    override fun onListenerConnected() {
        instance = this
        // Connected for real: any pending recovery ladder is done.
        cancelRecovery()
        val lastAliveBeforeConnect = runCatching {
            Prefs.lastListenerAliveAt(this)
        }.getOrDefault(0L)
        runCatching {
            Prefs.setLastListenerAliveAt(this, System.currentTimeMillis())
        }
        // 快速重连代次：这次连上换新代次，上一轮断开排的
        // 岛清理/重绑回调到点发现代次对不上，直接作废，
        // 不会把刚重连好的岛又清掉、也不会再触发一次重绑。
        val myEpoch = nextListenerEpoch()
        epoch = myEpoch
        // 岛媒体会话提供者与主动监听：正听歌时开岛/授权/重连
        // 都能主动查到在播会话，不等下一条通知。隔离失败。
        runCatching {
            IslandController.mediaSessionsProvider = { activeMediaSessions() }
            IslandController.activeNotificationsProvider = {
                runCatching {
                    activeNotifications?.map { sbn ->
                        val n = sbn.notification
                        val seedExtracted = if (n != null) extractText(n, sbnKey(sbn), updateMessagingSeen = false) else Extracted("", "")
                        val t = seedExtracted.title
                        val b = seedExtracted.body
                        IslandController.ActiveNotificationSeed(
                            sbnKey(sbn),
                            IslandController.notificationFingerprint(
                                sbn.packageName ?: "", t, b,
                                Logic.isCallCategory(n?.category)
                            ),
                            isCall = Logic.isCallCategory(n?.category),
                            packageName = sbn.packageName ?: "",
                            appLabel = appLabel(sbn.packageName ?: ""),
                            title = t,
                            body = b,
                            contentIntent = n?.contentIntent,
                        )
                    }
                }.getOrNull()
            }
            mediaProviderOwner = this
            registerActiveSessionsListener()
            IslandController.ensureStarted(this)
        }
        isConnected = true
        // Calls that ended while disconnected are forgotten, so
        // their keys cannot block a later announcement.
        var activeKeys: Set<String>? = null
        var activeSbns: List<StatusBarNotification>? = null
        var activeSeeds: List<IslandController.ActiveNotificationSeed>? = null
        runCatching {
            // 活跃名单 key 同样走兜底：岛事件 key 是兜底过的，
            // 名单里留 null 会把还活着的条目误判成已划掉删掉，
            // 重连对账种子化已见也对不上号。名单查不到
            // （activeNotifications 为 null）保持 null 表示
            // 未知，不能当空名单把还活着的条目全清掉。
            val active = activeNotifications
            if (active != null) {
                activeSbns = active.toList()
                activeKeys = active.map { sbnKey(it) }.toSet()
                activeSeeds = active.map { sbn ->
                    val n = sbn.notification
                    val seedExtracted = if (n != null) extractText(n, sbnKey(sbn), updateMessagingSeen = false) else Extracted("", "")
                        val t = seedExtracted.title
                        val b = seedExtracted.body
                    IslandController.ActiveNotificationSeed(
                        sbnKey(sbn),
                        IslandController.notificationFingerprint(
                            sbn.packageName ?: "", t, b,
                            Logic.isCallCategory(n?.category)
                        ),
                        isCall = Logic.isCallCategory(n?.category),
                        packageName = sbn.packageName ?: "",
                        appLabel = appLabel(sbn.packageName ?: ""),
                        title = t,
                        body = b,
                        contentIntent = n?.contentIntent,
                    )
                }
            }
            // Prune-and-replace under the same lock as every other
            // announcedCallKeys access, so a notification posted or
            // removed concurrently cannot be lost or resurrected.
            // 名单未知（null）时不清已播报来电记录，只查到才修剪。
            val keys = activeKeys
            if (keys != null) {
                synchronized(announcedCallKeys) {
                    val pruned = Logic.pruneAnnouncedCallKeys(
                        announcedCallKeys, keys,
                        System.currentTimeMillis()
                    )
                    announcedCallKeys.clear()
                    announcedCallKeys.putAll(pruned)
                }
            }
        }
        // 岛重连对账：断开期间划掉/结束的旧条目不弹，仍活跃的
        // 通知种子化已见（repost 不重复弹），充电/媒体按真实
        // 状态重查（岛关着时内部直接返回）。带代次排队：
        // 还没执行就又断开/重连了，这份旧对账作废不执行，
        // 只认最新一轮的活跃名单。
        val sessions = runCatching { activeMediaSessions() }.getOrNull()
        postIslandIfCurrent(myEpoch) {
            IslandController.onListenerReconnected(this, activeSeeds, sessions)
        }
        _isRunning.value = true
        // Own housekeeping, isolated: legacy checked-apps import and
        // record pruning must never break the listener or the app.
        runCatching { LegacyImport.importIfNeeded(this) }
        runCatching { Prefs.pruneOldRecords(this) }
        runCatching {
            Prefs.pruneGhostSelectedApps(this) { pkg ->
                runCatching {
                    packageManager.getApplicationInfo(pkg, 0)
                }.isSuccess
            }
        }
        // 通知栏开关开着就恢复前台通知（开机、更新、重连后都走这里）。
        runCatching { NotificationSwitch.refresh(this) }
        // 断开期间错过的勾选通知补记/补念（不重复念旧的，
        // 见 shouldCatchUp 与历史去重）。隔离失败不拖监听。
        val missed = activeSbns
        if (missed != null) {
            handler.post {
                runCatching { catchUpMissed(missed, lastAliveBeforeConnect) }
                    .onFailure { Log.e(TAG, "catch-up failed", it) }
            }
        }
    }

    /**
     * Reconnect catch-up: active notifications from ticked apps
     * that arrived while the listener was away are recorded and,
     * when the rules allow, spoken. Already-recorded or stale
     * ones are skipped, newest ten at most, oldest first.
     */
    private fun catchUpMissed(
        active: List<StatusBarNotification>,
        lastAliveBeforeConnect: Long
    ) {
        if (!isConnected) return
        val now = System.currentTimeMillis()
        val selected = Prefs.selectedApps(this)
        val candidates = active
            .filter { sbn ->
                val pkg = sbn.packageName
                pkg != null && pkg != packageName && pkg in selected &&
                    Logic.shouldCatchUp(
                        sbn.postTime, lastAliveBeforeConnect, now,
                        alreadyRecorded = false
                    )
            }
            .sortedBy { it.postTime }
            .takeLast(Logic.CATCH_UP_MAX_ITEMS)
        for (sbn in candidates) {
            runCatching { handleNotificationPosted(sbn, catchUp = true) }
                .onFailure { Log.e(TAG, "catch-up item failed", it) }
        }
    }

    override fun onDestroy() {
        // Only this instance's own delayed work (summary checks)
        // dies with it. The companion recovery ladder deliberately
        // survives destruction: a destroyed listener is exactly
        // when recovery must keep retrying.
        handler.removeCallbacksAndMessages(null)
        if (isConnected && instance === this) {
            runCatching {
                Prefs.setLastListenerAliveAt(
                    this, System.currentTimeMillis()
                )
            }
        }
        unregisterActiveSessionsListener()
        // 旧实例迟到销毁（新实例已连上）：全局状态全是新实例的，
        // 不清岛、不清提供者、不改连接标记，只退自己的监听。
        if (instance === this || instance == null) {
            if (isConnected) {
                // 换新代次再排清理：销毁前排的旧对账作废，
                // 这份清理是最新代次，照常执行。
                val myEpoch = nextListenerEpoch()
                epoch = myEpoch
                postIslandIfCurrent(myEpoch) {
                    IslandController.onListenerDisconnected(applicationContext)
                }
            }
            if (mediaProviderOwner === this) {
                IslandController.mediaSessionsProvider = null
                IslandController.activeNotificationsProvider = null
                mediaProviderOwner = null
            }
            if (instance === this) instance = null
            isConnected = false
            _isRunning.value = false
        }
        super.onDestroy()
    }

    /**
     * Show the 通知栏开关 notification as this service's foreground
     * notification. False when the system refuses (background-start
     * limits etc.); the caller then falls back to a plain one.
     */
    fun startSwitchForeground(): Boolean {
        val notification = NotificationSwitch.buildNotification(this)
            ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NotificationSwitch.NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NotificationSwitch.NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException and friends:
            // plain-notification fallback, never crash the listener.
            false
        }
    }

    /** Switch turned off: leave foreground and remove the notification. */
    fun stopSwitchForeground() {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (e: Exception) {
            // Not in foreground; nothing to stop.
        }
    }

    override fun onListenerDisconnected() {
        unregisterActiveSessionsListener()
        // 旧实例的断开迟到（新实例已连上）：全局状态是新实例的，
        // 不清岛、不换代次、不排重绑，只退自己的监听。
        if (instance !== this && instance != null) return
        // 换新代次：断开前排的重连对账作废；这份岛清理带新代次
        // 排队，快速重连后到点发现代次已变就作废不执行，
        // 改由重连对账按活跃名单收拾旧条目，不误清新状态。
        val myEpoch = nextListenerEpoch()
        epoch = myEpoch
        postIslandIfCurrent(myEpoch) {
            IslandController.onListenerDisconnected(applicationContext)
        }
        if (mediaProviderOwner === this) {
            IslandController.mediaSessionsProvider = null
            IslandController.activeNotificationsProvider = null
            mediaProviderOwner = null
        }
        isConnected = false
        runCatching {
            Prefs.setLastListenerAliveAt(this, System.currentTimeMillis())
        }
        // Nothing announced before the disconnect may block a call
        // after the rebind.
        synchronized(announcedCallKeys) {
            announcedCallKeys.clear()
            pendingCallKeys.clear()
        }
        _isRunning.value = false
        // The system or a vendor ROM dropped the binding. Recover
        // on the companion ladder (rebind, verify, toggle), which
        // survives this instance being destroyed.
        startRecovery(applicationContext)
    }

    /**
     * 一条通知的共享判定：内容提取与朗读判定只算一份，
     * 朗读用它决定念不念，岛用同一份标题/正文与 willSpeak
     * （reason 为空且来电没播报过才显声波）。音量 0、忽略词、
     * 去重、通话中、安静时段等全部走 Logic.ignoreReason，
     * 岛不再另算子集，内容也不再另提取，不漏弹不旧文。
     */
    private data class SpeakDecision(
        val title: String,
        val body: String,
        val appLabel: String,
        val isCallNotification: Boolean,
        val alreadyAnnounced: Boolean,
        val hash: Int,
        val reason: String?,
        /** Reason with call/ringing removed: null means "hold for
         *  the call and speak after", not "never speak". */
        val reasonWithoutCall: String?,
        val category: String?,
        val channelImportance: Int,
        val canBypassDnd: Boolean,
        val voipIncoming: Boolean,
        val ringing: Boolean,
    )

    /** Channel facts from the listener ranking, when available. */
    private fun channelFacts(
        sbn: StatusBarNotification
    ): Pair<Int, Boolean> {
        return try {
            val rankingMap = currentRanking
                ?: return Logic.IMPORTANCE_UNSPECIFIED to false
            val ranking = NotificationListenerService.Ranking()
            if (!rankingMap.getRanking(sbn.key, ranking)) {
                return Logic.IMPORTANCE_UNSPECIFIED to false
            }
            val channel = ranking.channel
            val importance = channel?.importance
                ?: Logic.IMPORTANCE_UNSPECIFIED
            val canBypass = (channel?.canBypassDnd() ?: false) ||
                ranking.matchesInterruptionFilter()
            importance to canBypass
        } catch (e: Exception) {
            Log.w(TAG, "ranking lookup failed", e)
            Logic.IMPORTANCE_UNSPECIFIED to false
        }
    }

    private fun bluetoothOutputActive(audio: AudioManager): Boolean =
        try {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    device.type == AudioDeviceInfo.TYPE_HEARING_AID
            }
        } catch (e: Exception) {
            false
        }

    private fun evaluateNotification(
        sbn: StatusBarNotification,
        notification: Notification,
        packageName: String,
        appSelected: Boolean,
    ): SpeakDecision {
        val extras = notification.extras
        val appLabel = appLabel(packageName)
        val extracted = extractText(notification, sbnKey(sbn))
        val title = extracted.title
        val body = extracted.body
        val now = System.currentTimeMillis()
        val isCallNotification = Logic.isCallCategory(notification.category)
        // One announcement per incoming call: the key is only
        // remembered as announced after the announcement really
        // finished (see outcome handling); while it is queued or
        // speaking it sits in pendingCallKeys so reposts do not
        // double-announce, and a failed announcement clears the
        // pending key so a repost can retry.
        val alreadyAnnounced = isCallNotification &&
            synchronized(announcedCallKeys) {
                Logic.isCallAnnounced(
                    announcedCallKeys, sbnKey(sbn), now
                ) || Logic.isCallAnnounced(
                    pendingCallKeys, sbnKey(sbn), now
                )
            }

        val calendar = Calendar.getInstance()
        val minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60 +
            calendar.get(Calendar.MINUTE)

        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val screenInteractiveAndUnlocked =
            power.isInteractive && !keyguard.isKeyguardLocked

        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ringerSilentOrVibrate =
            audio.ringerMode == AudioManager.RINGER_MODE_SILENT ||
                audio.ringerMode == AudioManager.RINGER_MODE_VIBRATE

        val (channelImportance, canBypassDnd) = channelFacts(sbn)
        val notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val interruptionFilter = try {
            notificationManager.currentInterruptionFilter
        } catch (e: Exception) {
            Log.w(TAG, "interruption filter lookup failed", e)
            Logic.FILTER_ALL
        }
        val doNotDisturb = Logic.dndBlocks(
            interruptionFilter, canBypassDnd,
            channelImportance, notification.category
        )
        val mediaVolumeZero = Logic.mediaVolumeBlocks(
            audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0,
            bluetoothOutputActive(audio)
        )

        val ignoreWords = Logic.parseIgnoreWords(Prefs.ignoreWords(this))
        // Dedupe identity includes the notification key (and the
        // newest chat message time), so the same text in a
        // different notification is not killed as a repeat.
        val hash = Logic.dedupeHash(
            packageName, sbnKey(sbn), title, body, extracted.messageTimeMs
        )
        val audioMode = SpeakEngine.audioMode(this)
        val notificationAgeMs = now - sbn.postTime
        val voipIncoming = Logic.isVoipIncomingCall(
            audioMode, isCallNotification,
            usesChronometer = extras?.getBoolean(
                Notification.EXTRA_SHOW_CHRONOMETER, false
            ) ?: false,
            hasFullScreenIntent = notification.fullScreenIntent != null,
            notificationAgeMs = notificationAgeMs
        )
        val ringing = Logic.isRingingAudioMode(audioMode) || voipIncoming
        val inCall = Logic.isAnsweredCallAudioMode(audioMode) && !voipIncoming
        // Repeat = really spoken inside the window, or the identical
        // notification is already speaking / queued right now. Call
        // announcements are exempt from the spoken-record window:
        // a redial seconds later must announce again (the announced
        // key, cleared on removal, guards the same call).
        val isRepeat = !isCallNotification && (
            Logic.isRepeat(
                hash, Prefs.spokenRecords(this), now, Logic.REPEAT_WINDOW_MS
            ) || SpeakEngine.isActiveHash(hash)
            )
        val progressMax =
            extras?.getInt(Notification.EXTRA_PROGRESS_MAX, 0) ?: 0
        val progress = extras?.getInt(Notification.EXTRA_PROGRESS, 0) ?: 0
        val progressIndeterminate = extras?.getBoolean(
            Notification.EXTRA_PROGRESS_INDETERMINATE, false
        ) ?: false
        val isProgressLike = Logic.isProgressLike(
            isOngoing = sbn.isOngoing,
            category = notification.category,
            hasProgress = progressMax > 0,
            progress = progress,
            progressMax = progressMax,
            progressIndeterminate = progressIndeterminate
        )
        val isGroupSummary =
            (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0

        val input = Logic.Input(
            masterEnabled = Prefs.masterEnabled(this),
            appSelected = appSelected,
            isGroupSummary = isGroupSummary,
            skipGroupSummary = Prefs.skipGroupSummary(this),
            quietEnabled = Prefs.quietEnabled(this),
            inQuietWindow = Logic.inQuietTime(
                minuteOfDay,
                Prefs.quietStart(this),
                Prefs.quietEnd(this)
            ),
            screenOnSpeak = Prefs.screenOnSpeak(this),
            screenInteractiveAndUnlocked = screenInteractiveAndUnlocked,
            silentNoSpeak = Prefs.silentNoSpeak(this),
            ringerSilentOrVibrate = ringerSilentOrVibrate,
            inCall = inCall,
            hasIgnoreWord = Logic.containsIgnoreWord(
                "$title $body",
                ignoreWords
            ),
            dedupeEnabled = Prefs.dedupe(this),
            isRepeat = isRepeat,
            hasContent = title.isNotBlank() || body.isNotBlank() ||
                Prefs.readMode(this) == 1,
            isProgressLike = isProgressLike,
            groupHasChildren = groupHasChildren(sbn, notification),
            mediaVolumeZero = mediaVolumeZero,
            doNotDisturb = doNotDisturb,
            dndNoSpeak = Prefs.dndNoSpeak(this),
            isCallNotification = isCallNotification,
            ringing = ringing,
            silentChannel = Logic.isSilentChannel(channelImportance),
            groupSummaryHasContent = Logic.summaryHasRealContent(body)
        )

        return SpeakDecision(
            title = title,
            body = body,
            appLabel = appLabel,
            isCallNotification = isCallNotification,
            alreadyAnnounced = alreadyAnnounced,
            hash = hash,
            reason = Logic.ignoreReason(input),
            reasonWithoutCall = Logic.ignoreReason(
                input.copy(inCall = false, ringing = false)
            ),
            category = notification.category,
            channelImportance = channelImportance,
            canBypassDnd = canBypassDnd,
            voipIncoming = voipIncoming,
            ringing = ringing,
        )
    }

    /**
     * Pre-start recheck for a queued item: quiet hours, DND,
     * silent/vibrate, volume, screen, master switch, ticked state
     * and ignore words are all re-read at the moment speaking
     * would start. Call state is the engine's job (hold, not
     * drop), so it is not rechecked here.
     */
    private fun recheckReason(
        packageName: String,
        title: String,
        body: String,
        category: String?,
        channelImportance: Int,
        canBypassDnd: Boolean,
        isCallNotification: Boolean
    ): String? {
        val calendar = Calendar.getInstance()
        val minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60 +
            calendar.get(Calendar.MINUTE)
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val interruptionFilter = try {
            notificationManager.currentInterruptionFilter
        } catch (e: Exception) {
            Logic.FILTER_ALL
        }
        val input = Logic.Input(
            masterEnabled = Prefs.masterEnabled(this),
            appSelected = packageName in Prefs.selectedApps(this),
            isGroupSummary = false,
            skipGroupSummary = false,
            quietEnabled = Prefs.quietEnabled(this),
            inQuietWindow = Logic.inQuietTime(
                minuteOfDay, Prefs.quietStart(this), Prefs.quietEnd(this)
            ),
            screenOnSpeak = Prefs.screenOnSpeak(this),
            screenInteractiveAndUnlocked =
                power.isInteractive && !keyguard.isKeyguardLocked,
            silentNoSpeak = Prefs.silentNoSpeak(this),
            ringerSilentOrVibrate =
                audio.ringerMode == AudioManager.RINGER_MODE_SILENT ||
                    audio.ringerMode == AudioManager.RINGER_MODE_VIBRATE,
            inCall = false,
            hasIgnoreWord = Logic.containsIgnoreWord(
                "$title $body",
                Logic.parseIgnoreWords(Prefs.ignoreWords(this))
            ),
            dedupeEnabled = false,
            isRepeat = false,
            hasContent = true,
            mediaVolumeZero = Logic.mediaVolumeBlocks(
                audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0,
                bluetoothOutputActive(audio)
            ),
            doNotDisturb = Logic.dndBlocks(
                interruptionFilter, canBypassDnd,
                channelImportance, category
            ),
            dndNoSpeak = Prefs.dndNoSpeak(this),
            isCallNotification = isCallNotification,
            ringing = false,
            silentChannel = Logic.isSilentChannel(channelImportance)
        )
        return Logic.ignoreReason(input)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val posted = sbn ?: return
        try {
            handleNotificationPosted(posted, catchUp = false)
        } catch (e: Throwable) {
            // A decision failure must never crash the listener
            // (that deafens every later notification). Ticked
            // apps get a history entry naming the failure.
            Log.e(TAG, "notification handling failed", e)
            runCatching {
                val pkg = posted.packageName ?: return@runCatching
                if (pkg != packageName &&
                    pkg in Prefs.selectedApps(this)
                ) {
                    val extracted = runCatching {
                        extractText(
                            posted.notification, sbnKey(posted),
                            updateMessagingSeen = false
                        )
                    }.getOrNull()
                    Prefs.addHistory(
                        this,
                        Prefs.HistoryEntry(
                            System.currentTimeMillis(), appLabel(pkg),
                            extracted?.title.orEmpty(),
                            extracted?.body.orEmpty(),
                            "没念：判定出错"
                        )
                    )
                }
            }.onFailure { Log.e(TAG, "failure history write failed", it) }
        }
    }

    private fun handleNotificationPosted(
        sbn: StatusBarNotification,
        catchUp: Boolean,
        summaryDelayed: Boolean = false
    ) {
        val notification = sbn.notification ?: return
        if (notification.extras == null) return
        val packageName = sbn.packageName ?: return
        if (packageName == this.packageName) return
        touchAlive()

        val selected = Prefs.selectedApps(this)
        val appSelected = packageName in selected
        val islandOn = runCatching { IslandController.canShow(this) }
            .getOrDefault(false)
        if (!islandOn) {
            runCatching { IslandController.checkPermissionAtEntry(this) }
        }
        if (!appSelected) {
            // Unticked: never stored, never spoken. Two cheap
            // things only: a throttled package-mismatch diagnostic
            // (same label as a ticked app / default SMS package),
            // and, when the island is on, title/body extraction
            // for display. The full speak decision is not run for
            // unticked apps (willSpeak is always false for them),
            // so the main thread does no heavy judging here.
            runCatching { maybeRecordPackageDiagnostic(packageName, selected) }
                .onFailure { Log.w(TAG, "package diagnostic failed", it) }
            if (islandOn && isConnected && instance === this) {
                runCatching {
                    val extracted = extractText(notification, sbnKey(sbn))
                    IslandController.onNotification(
                        this, sbn,
                        title = extracted.title,
                        body = extracted.body,
                        appLabel = appLabel(packageName),
                        willSpeak = false,
                    )
                    forwardMediaSessions()
                }.onFailure { Log.w(TAG, "island forward failed", it) }
            }
            return
        }

        // Group summary with real content: wait briefly for child
        // notifications. Children arriving speak themselves and
        // the summary is then skipped; if no child carries the
        // content, the summary speaks it instead of both sides
        // losing it.
        val isGroupSummary =
            (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (isGroupSummary && !catchUp && !summaryDelayed) {
            val peek = extractText(
                notification, sbnKey(sbn), updateMessagingSeen = false
            )
            if (Logic.summaryHasRealContent(peek.body)) {
                val key = sbnKey(sbn)
                pendingSummaries.remove(key)?.let {
                    handler.removeCallbacks(it)
                }
                val runnable = Runnable {
                    pendingSummaries.remove(key)
                    runCatching {
                        handleNotificationPosted(
                            sbn, catchUp = false, summaryDelayed = true
                        )
                    }.onFailure {
                        Log.e(TAG, "delayed summary failed", it)
                    }
                }
                pendingSummaries[key] = runnable
                handler.postDelayed(runnable, SUMMARY_DELAY_MS)
                return
            }
        }

        val decision = evaluateNotification(
            sbn, notification, packageName, appSelected = true
        )
        val title = decision.title
        val body = decision.body
        val appLabel = decision.appLabel
        val isCallNotification = decision.isCallNotification
        val hash = decision.hash
        val now = System.currentTimeMillis()
        val entryAt = if (catchUp) sbn.postTime else now

        // Catch-up must not record or speak what was already
        // handled before the disconnect.
        if (catchUp && Prefs.hasRecentHistory(
                this, appLabel, title, body, sbn.postTime - 60_000L
            )
        ) {
            return
        }

        // Dust 岛转发（各走各的）：同一份提取与判定，隔离失败。
        // 补记的旧通知不转发，岛重连对账已种子化。
        if (!catchUp) {
            runCatching {
                if (islandOn && isConnected && instance === this) {
                    IslandController.onNotification(
                        this, sbn,
                        title = title,
                        body = body,
                        appLabel = appLabel,
                        willSpeak = decision.reason == null &&
                            !decision.alreadyAnnounced,
                    )
                    forwardMediaSessions()
                }
            }.onFailure { Log.w(TAG, "island forward failed", it) }
        }

        val pruneNow = System.currentTimeMillis()
        if (pruneNow - lastPruneAt >= PRUNE_INTERVAL_MS) {
            lastPruneAt = pruneNow
            Prefs.pruneOldRecords(this)
        }

        if (decision.alreadyAnnounced) return

        // Stale call from the disconnect window: record, never
        // announce a call that already ended.
        if (catchUp && isCallNotification && !decision.ringing) {
            Prefs.addHistory(
                this,
                Prefs.HistoryEntry(
                    entryAt, appLabel, title, body,
                    "没念：断开期间来电，已结束"
                )
            )
            return
        }

        val reason = decision.reason
        val heldForCall = reason != null &&
            decision.reasonWithoutCall == null &&
            (reason == "通话中" || reason == "响铃中")
        if (reason != null && !heldForCall) {
            Prefs.addHistory(
                this,
                Prefs.HistoryEntry(entryAt, appLabel, title, body, "没念：$reason")
            )
            return
        }

        val speech = if (isCallNotification) {
            Logic.composeCallSpeech(appLabel, title, body)
        } else {
            Logic.composeSpeech(
                appLabel = appLabel,
                title = title,
                body = body,
                mode = Prefs.readMode(this),
                maxLength = Prefs.maxLength(this)
            )
        }
        val historyId = Prefs.addHistory(
            this,
            Prefs.HistoryEntry(
                entryAt, appLabel, title, body,
                when {
                    heldForCall -> "通话中，挂断后补念"
                    catchUp -> "断开期间收到，排队中"
                    else -> "排队中"
                }
            )
        )
        if (isCallNotification) {
            synchronized(announcedCallKeys) {
                pendingCallKeys[sbnKey(sbn)] = System.currentTimeMillis()
            }
        }
        val appContext = applicationContext
        val key = sbnKey(sbn)
        SpeakEngine.speak(
            this, speech,
            dedupeHash = hash,
            isCallAnnouncement = isCallNotification,
            notificationKey = key,
            priority = Logic.queuePriority(
                category = decision.category,
                channelImportance = decision.channelImportance,
                hasVerificationCode =
                    Logic.extractVerificationCode("$title $body") != null,
                isCallAnnouncement = isCallNotification,
                isManual = false
            ),
            holdForCall = true,
            allowInCommunication = decision.voipIncoming,
            recheck = {
                // Call announcements are time-critical and already
                // passed every rule; ordinary items recheck.
                if (isCallNotification) {
                    null
                } else {
                    recheckReason(
                        packageName, title, body, decision.category,
                        decision.channelImportance,
                        decision.canBypassDnd, isCallNotification
                    )
                }
            },
            onDropped = { droppedReason ->
                if (isCallNotification) {
                    synchronized(announcedCallKeys) {
                        pendingCallKeys.remove(key)
                    }
                }
                Prefs.updateHistoryResult(
                    appContext, historyId, "没念：$droppedReason"
                )
            }
        ) { outcome ->
            when (outcome) {
                SpeakEngine.Outcome.DONE -> {
                    if (isCallNotification) {
                        // Only a finished announcement is remembered;
                        // a failed/stopped one may retry on repost.
                        synchronized(announcedCallKeys) {
                            pendingCallKeys.remove(key)
                            announcedCallKeys[key] =
                                System.currentTimeMillis()
                        }
                    }
                    Prefs.recordSpoken(appContext, hash, System.currentTimeMillis())
                    Prefs.updateHistoryResult(appContext, historyId, "已朗读")
                }
                SpeakEngine.Outcome.STOPPED -> {
                    if (isCallNotification) {
                        synchronized(announcedCallKeys) {
                            pendingCallKeys.remove(key)
                        }
                    }
                    Prefs.updateHistoryResult(appContext, historyId, "没念完：被停下")
                }
                SpeakEngine.Outcome.FAILED -> {
                    if (isCallNotification) {
                        synchronized(announcedCallKeys) {
                            pendingCallKeys.remove(key)
                        }
                    }
                    val detail = SpeakEngine.lastFailureDetail
                    Prefs.updateHistoryResult(
                        appContext, historyId,
                        if (detail != null) "没念成：$detail"
                        else "没念成：语音引擎出错"
                    )
                }
                SpeakEngine.Outcome.FAILED_NO_CHINESE_VOICE -> {
                    if (isCallNotification) {
                        synchronized(announcedCallKeys) {
                            pendingCallKeys.remove(key)
                        }
                    }
                    Prefs.updateHistoryResult(
                        appContext, historyId,
                        "没念成：手机里没有可用的中文语音"
                    )
                }
            }
        }
    }

    /** Throttled alive stamp: proves the listener was working. */
    private fun touchAlive() {
        val now = System.currentTimeMillis()
        if (now - lastAliveTouchAt < 30_000L) return
        lastAliveTouchAt = now
        runCatching { Prefs.setLastListenerAliveAt(this, now) }
    }

    // Cached label/default-SMS facts for the diagnostic, refreshed
    // at most once a minute so unticked notifications stay cheap.
    private var diagnosticCacheAt = 0L
    private var diagnosticSelectedLabels: Set<String> = emptySet()
    private var diagnosticDefaultSms: String? = null

    private fun maybeRecordPackageDiagnostic(
        packageName: String,
        selected: Set<String>
    ) {
        if (selected.isEmpty() || !Prefs.masterEnabled(this)) return
        val now = System.currentTimeMillis()
        if (now - diagnosticCacheAt >= 60_000L) {
            diagnosticCacheAt = now
            diagnosticSelectedLabels =
                selected.map { appLabel(it) }.toSet()
            diagnosticDefaultSms = runCatching {
                Telephony.Sms.getDefaultSmsPackage(this)
            }.getOrNull()
        }
        val label = appLabel(packageName)
        val should = Logic.shouldRecordPackageDiagnostic(
            isDefaultSmsPackage = packageName == diagnosticDefaultSms,
            sameLabelAsTicked = label in diagnosticSelectedLabels,
            anyTicked = selected.isNotEmpty(),
            masterEnabled = true,
            lastDiagnosticAtMs =
                Prefs.lastPackageDiagnosticAt(this, packageName),
            nowMs = now
        )
        if (!should) return
        Prefs.setLastPackageDiagnosticAt(this, packageName, now)
        // No title/body stored: only which package was not ticked.
        Prefs.addHistory(
            this,
            Prefs.HistoryEntry(
                now, label, "",
                "包名 $packageName 未勾选，这个应用的通知不会朗读",
                "没念：勾选的不是这个应用"
            )
        )
    }

    /**
     * True when this group summary has single child notifications
     * alongside it. The children carry the real content, so the
     * summary would only repeat them.
     */
    private fun groupHasChildren(
        sbn: StatusBarNotification,
        notification: Notification
    ): Boolean {
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0) {
            return false
        }
        return try {
            // Only children posted around the same time carry this
            // summary's content. Old children still in the shade
            // must not suppress a fresh summary, or the new
            // content is lost from both sides.
            activeNotifications?.any { other ->
                sbnKey(other) != sbnKey(sbn) &&
                    other.packageName == sbn.packageName &&
                    other.groupKey == sbn.groupKey &&
                    (other.notification.flags and
                        Notification.FLAG_GROUP_SUMMARY) == 0 &&
                    other.postTime >= sbn.postTime - 60_000L
            } ?: false
        } catch (e: Exception) {
            Log.w(TAG, "group children lookup failed", e)
            false
        }
    }

    private fun appLabel(packageName: String): String = try {
        val info = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(info).toString()
    } catch (e: Exception) {
        packageName
    }

    private data class Extracted(
        val title: String,
        val body: String,
        val messageTimeMs: Long = 0L
    )

    /**
     * Pull title/body out of a notification: MessagingStyle (every
     * new message, group name as title, own messages skipped),
     * InboxStyle lines, big text, plain text. Messaging seen-state
     * is tracked per notification key so an updated conversation
     * speaks only the messages that are actually new.
     */
    private fun extractText(
        notification: Notification,
        notificationKey: String,
        updateMessagingSeen: Boolean = true
    ): Extracted {
        val extras = notification.extras ?: return Extracted("", "")
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?.trim().orEmpty()
        var body = ""
        var messageTimeMs = 0L

        val messageBundles = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!messageBundles.isNullOrEmpty()) {
            val selfPerson = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                extras.getParcelable<android.app.Person>(
                    Notification.EXTRA_MESSAGING_PERSON
                )
            } else {
                null
            }
            val selfName = selfPerson?.name?.toString()?.trim()
                ?: extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)
                    ?.toString()?.trim()
            val messages = messageBundles.mapNotNull { raw ->
                val bundle = raw as? android.os.Bundle ?: return@mapNotNull null
                val person = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    bundle.getParcelable<android.app.Person>("sender_person")
                } else {
                    null
                }
                val sender = person?.name?.toString()?.trim()
                    ?: bundle.getCharSequence("sender")?.toString()?.trim()
                        .orEmpty()
                val text = bundle.getCharSequence("text")?.toString()?.trim()
                    .orEmpty()
                val time = bundle.getLong("time", 0L)
                val isSelf = when {
                    person?.key != null && selfPerson?.key != null ->
                        person.key == selfPerson.key
                    sender.isNotEmpty() && !selfName.isNullOrEmpty() ->
                        sender == selfName
                    else -> false
                }
                Logic.ChatMessage(sender, text, time, isSelf)
            }
            if (messages.isNotEmpty()) {
                val conversationTitle =
                    extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
                        ?.toString()?.trim().orEmpty()
                val isGroup = extras.getBoolean(
                    Notification.EXTRA_IS_GROUP_CONVERSATION, false
                ) || conversationTitle.isNotEmpty()
                val lastSeen = synchronized(messagingSeen) {
                    messagingSeen[notificationKey] ?: 0L
                }
                val (msgTitle, msgBody, newestSeen) = Logic.composeMessaging(
                    conversationTitle = conversationTitle.ifEmpty { title },
                    isGroup = isGroup,
                    messages = messages,
                    lastSeenTimeMs = lastSeen
                )
                if (updateMessagingSeen && newestSeen > lastSeen) {
                    synchronized(messagingSeen) {
                        messagingSeen[notificationKey] = newestSeen
                        // Bound the map; oldest entries go first.
                        while (messagingSeen.size > 100) {
                            messagingSeen.remove(messagingSeen.keys.first())
                        }
                    }
                }
                if (msgTitle.isNotEmpty()) title = msgTitle
                body = msgBody
                messageTimeMs = newestSeen
            }
        }

        if (body.isEmpty()) {
            // InboxStyle: the lines are the content; EXTRA_TEXT is
            // usually just a count summary.
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (!lines.isNullOrEmpty()) {
                body = lines.map { it.toString().trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("；")
            }
        }
        if (body.isEmpty()) {
            body = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?.trim().orEmpty()
        }
        if (body.isEmpty()) {
            body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.trim().orEmpty()
        }
        if (body.isEmpty()) {
            body = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
                ?.trim().orEmpty()
        }
        if (title.isEmpty()) {
            title = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
                ?.trim().orEmpty()
        }
        return Extracted(title, body, messageTimeMs)
    }

    /** 当前活跃媒体会话；查不到/没权限返回 null 表示未知，不清常驻。 */
    private fun activeMediaSessions(): List<MediaController>? = try {
        val manager = getSystemService(MediaSessionManager::class.java)
        manager?.getActiveSessions(
            ComponentName(this, SpeakService::class.java)
        )
    } catch (e: Exception) {
        null
    }

    /**
     * 主动监听活跃会话变化：正听歌开岛、播放器起停都不等下一条
     * 通知，岛立刻对账出现/消失。断开/销毁时反注册。
     */
    private fun registerActiveSessionsListener() {
        if (activeSessionsListener != null) return
        val manager = getSystemService(MediaSessionManager::class.java)
            ?: return
        val listener =
            MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
                runCatching {
                    // 旧实例/断开后排队的会话回调不转发。
                    if (isConnected && instance === this &&
                        IslandController.canShow(this)
                    ) {
                        IslandController.onMediaSessions(
                            this, controllers ?: emptyList(),
                        )
                    }
                }
            }
        manager.addOnActiveSessionsChangedListener(
            listener,
            ComponentName(this, SpeakService::class.java),
            handler,
        )
        activeSessionsListener = listener
    }

    private fun unregisterActiveSessionsListener() {
        val listener = activeSessionsListener ?: return
        activeSessionsListener = null
        runCatching {
            getSystemService(MediaSessionManager::class.java)
                ?.removeOnActiveSessionsChangedListener(listener)
        }
    }

    /** 听歌常驻：活跃媒体会话转发给岛，隔离失败。 */
    private fun forwardMediaSessions() {
        // 断开/旧实例迟到回调不转发，免得把重连对账的媒体状态覆盖回去。
        if (!isConnected || instance !== this) return
        if (!IslandController.canShow(this)) return
        runCatching {
            activeMediaSessions()?.let {
                IslandController.onMediaSessions(this, it)
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        onNotificationRemovedInternal(sbn, reason = 0)
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: NotificationListenerService.RankingMap?,
        reason: Int
    ) {
        onNotificationRemovedInternal(sbn, reason)
    }

    private fun onNotificationRemovedInternal(
        sbn: StatusBarNotification?,
        reason: Int
    ) {
        // 移除一律转发给岛按 key 删（岛关着时内部零成本返回；
        // 权限撤销期间也要清抑制/已见，恢复后不弹旧条目）。
        runCatching {
            sbn?.let { IslandController.onNotificationRemoved(this, sbnKey(it)) }
            forwardMediaSessions()
        }.onFailure { Log.w(TAG, "island removal forward failed", it) }
        if (sbn != null) {
            val key = sbnKey(sbn)
            pendingSummaries.remove(key)?.let { handler.removeCallbacks(it) }
            // 划掉/点开/应用自取消：排队的这条不念，正在念的停下。
            // 分组汇总的系统清理不误杀子通知。
            if (Logic.shouldDropOnRemoval(reason)) {
                runCatching {
                    SpeakEngine.dropForNotification(key, "通知已划掉")
                }.onFailure { Log.w(TAG, "drop on removal failed", it) }
            }
            synchronized(announcedCallKeys) {
                announcedCallKeys.remove(key)
                pendingCallKeys.remove(key)
            }
            synchronized(messagingSeen) { messagingSeen.remove(key) }
        }
    }

    companion object {
        private const val TAG = "DustSkipSpeak"
        private const val SUMMARY_DELAY_MS = 2_500L

        /** Keys of call notifications whose announcement finished
         *  (key -> when). Written only on DONE, so a failed or
         *  stopped announcement can retry on repost. */
        private val announcedCallKeys: MutableMap<String, Long> =
            java.util.Collections.synchronizedMap(mutableMapOf())

        /** Call announcements queued/speaking right now. */
        private val pendingCallKeys: MutableMap<String, Long> =
            java.util.Collections.synchronizedMap(mutableMapOf())

        /** Newest chat message time handled per notification key. */
        private val messagingSeen: MutableMap<String, Long> =
            java.util.Collections.synchronizedMap(
                java.util.LinkedHashMap()
            )

        /** Last 24-hour history prune, throttled to 10 minutes. */
        @Volatile
        private var lastPruneAt = 0L
        private const val PRUNE_INTERVAL_MS = 10L * 60 * 1000

        /**
         * 监听代次：每次连上/断开/销毁都递增。岛的断开清理与
         * 重连对账都带当时代次排到主线程，执行前校验仍是最新
         * 代次才真正通知岛——快速断开重连时旧 post 作废，
         * 不清新状态、不拿旧活跃名单对账。
         */
        @Volatile
        private var listenerEpoch = 0

        @Synchronized
        private fun nextListenerEpoch(): Int = ++listenerEpoch

        /** 媒体会话提供者的主人实例，旧实例销毁不误清新实例的。 */
        @Volatile
        private var mediaProviderOwner: SpeakService? = null

        private val islandHandler = Handler(Looper.getMainLooper())

        private fun postIslandIfCurrent(
            capturedEpoch: Int,
            action: () -> Unit,
        ) {
            islandHandler.post {
                if (capturedEpoch != listenerEpoch) return@post
                runCatching { action() }
                    .onFailure { Log.w(TAG, "island post failed", it) }
            }
        }

        /** Whether the system currently has this listener bound.
         *  Only set by onListenerConnected / cleared on disconnect,
         *  destroy, or a failed liveness probe. */
        @Volatile
        var isConnected: Boolean = false
            private set

        private val _isRunning = MutableStateFlow(false)

        /** UI-facing bound state; reading it never touches storage. */
        val isRunning: StateFlow<Boolean> = _isRunning

        /** The running listener service, for the 通知栏开关
         *  foreground notification. Null when not bound/created. */
        @Volatile
        var instance: SpeakService? = null
            private set

        /**
         * Liveness probe: a bound listener can list active
         * notifications; a dead binding throws or returns null.
         * A failed probe clears the residual connected flags so
         * recovery is never blocked by a stale "running" state.
         */
        fun probeAlive(): Boolean {
            val service = instance ?: return false
            if (!isConnected) return false
            val alive = try {
                service.activeNotifications != null
            } catch (e: Exception) {
                Log.w(TAG, "listener probe failed", e)
                false
            }
            if (!alive) {
                isConnected = false
                _isRunning.value = false
            }
            return alive
        }

        /** True/false when known, null when the listener is away. */
        fun hasActiveCallNotification(): Boolean? {
            val service = instance ?: return null
            if (!isConnected) return null
            return try {
                service.activeNotifications?.any {
                    Logic.isCallCategory(it.notification?.category)
                }
            } catch (e: Exception) {
                Log.w(TAG, "active call lookup failed", e)
                null
            }
        }

        // Recovery ladder lives on the companion handler, never on
        // a service instance: destroying the instance (update,
        // rebind, ROM kill) must not cancel the retries that bring
        // the listener back. A generation counter invalidates a
        // ladder once connected or superseded.
        private val recoveryHandler = Handler(Looper.getMainLooper())

        @Volatile
        private var recoveryGeneration = 0

        private fun cancelRecovery() {
            recoveryGeneration += 1
        }

        private fun startRecovery(context: Context) {
            val generation = ++recoveryGeneration
            scheduleRecoveryStep(context.applicationContext, 0, generation)
        }

        private fun scheduleRecoveryStep(
            appContext: Context,
            attempt: Int,
            generation: Int
        ) {
            if (generation != recoveryGeneration) return
            if (probeAlive()) return
            val granted = NotificationManagerCompat
                .getEnabledListenerPackages(appContext)
                .contains(appContext.packageName)
            if (!granted) {
                Log.w(TAG, "listener recovery: access not granted")
                return
            }
            when (Logic.recoveryStep(attempt)) {
                Logic.RecoveryStep.GIVE_UP -> {
                    Log.e(TAG, "listener recovery gave up after $attempt tries")
                    return
                }
                Logic.RecoveryStep.REBIND -> {
                    try {
                        requestRebind(
                            ComponentName(appContext, SpeakService::class.java)
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "requestRebind failed", e)
                    }
                }
                Logic.RecoveryStep.TOGGLE_COMPONENT -> {
                    try {
                        val component =
                            ComponentName(appContext, SpeakService::class.java)
                        val pm = appContext.packageManager
                        pm.setComponentEnabledSetting(
                            component,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP
                        )
                        pm.setComponentEnabledSetting(
                            component,
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "component toggle failed", e)
                    }
                }
            }
            // Verify, do not assume: only a live probe ends the
            // ladder; otherwise back off and try the next rung.
            recoveryHandler.postDelayed({
                if (generation != recoveryGeneration) return@postDelayed
                if (probeAlive()) return@postDelayed
                scheduleRecoveryStep(appContext, attempt + 1, generation)
            }, Logic.recoveryDelayMs(attempt))
        }

        /**
         * Called when the app is opened/returned to, after boot
         * and after an app update. Access can be granted while the
         * binding is dead (vendor ROMs kill it, updates drop it),
         * leaving the home screen looking normal but deaf. Probes
         * first; a dead or residual state starts the recovery
         * ladder (rebind, verify, toggle component, verify).
         */
        fun ensureListenerConnected(context: Context) {
            val appContext = context.applicationContext
            if (probeAlive()) return
            val granted = NotificationManagerCompat
                .getEnabledListenerPackages(appContext)
                .contains(appContext.packageName)
            if (!granted) return
            // Residual flags from a dead binding must not make the
            // UI claim reading is on while recovery runs.
            isConnected = false
            _isRunning.value = false
            startRecovery(appContext)
        }
    }
}
