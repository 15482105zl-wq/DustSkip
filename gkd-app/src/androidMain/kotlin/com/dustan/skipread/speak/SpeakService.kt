package com.dustan.skipread.speak

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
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
    private var rebindAttempts = 0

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
        instance = this
    }

    override fun onListenerConnected() {
        instance = this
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
                        val (t, b) = if (n != null) extractText(n) else "" to ""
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
        rebindAttempts = 0
        isConnected = true
        // Calls that ended while disconnected are forgotten, so
        // their keys cannot block a later announcement.
        var activeKeys: Set<String>? = null
        var activeSeeds: List<IslandController.ActiveNotificationSeed>? = null
        runCatching {
            // 活跃名单 key 同样走兜底：岛事件 key 是兜底过的，
            // 名单里留 null 会把还活着的条目误判成已划掉删掉，
            // 重连对账种子化已见也对不上号。名单查不到
            // （activeNotifications 为 null）保持 null 表示
            // 未知，不能当空名单把还活着的条目全清掉。
            val active = activeNotifications
            if (active != null) {
                activeKeys = active.map { sbnKey(it) }.toSet()
                activeSeeds = active.map { sbn ->
                    val n = sbn.notification
                    val (t, b) = if (n != null) extractText(n) else "" to ""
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
        // 通知栏开关开着就恢复前台通知（开机、更新、重连后都走这里）。
        runCatching { NotificationSwitch.refresh(this) }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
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
        // Nothing announced before the disconnect may block a call
        // after the rebind.
        synchronized(announcedCallKeys) { announcedCallKeys.clear() }
        _isRunning.value = false
        // The system or a vendor ROM dropped the binding. Ask for a
        // rebind instead of sitting silently "enabled" but deaf;
        // back off so a permanently revoked grant cannot loop.
        if (rebindAttempts >= MAX_REBIND_ATTEMPTS) return
        rebindAttempts += 1
        val delay = REBIND_BASE_DELAY_MS * rebindAttempts
        val appContext = applicationContext
        handler.postDelayed({
            // 已快速重连上：这份旧重绑作废，别把好好的连接
            // 再打断重绑一轮。
            if (epoch != myEpoch || isConnected) return@postDelayed
            try {
                requestRebind(ComponentName(appContext, SpeakService::class.java))
            } catch (e: Exception) {
                // Access revoked in the meantime; the guide dialog in
                // the app is the way back.
            }
        }, delay)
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
    )

    private fun evaluateNotification(
        sbn: StatusBarNotification,
        notification: Notification,
        packageName: String,
        appSelected: Boolean,
    ): SpeakDecision {
        val extras = notification.extras
        val appLabel = appLabel(packageName)
        val (title, body) = extractText(notification)
        val now = System.currentTimeMillis()
        val isCallNotification = Logic.isCallCategory(notification.category)
        // One announcement per incoming call: the same call
        // notification is reposted as it updates (timer, buttons),
        // and those updates must not announce again. The key is
        // remembered once an announcement is accepted and forgotten
        // when the notification goes away.
        val alreadyAnnounced = isCallNotification &&
            synchronized(announcedCallKeys) {
                Logic.isCallAnnounced(
                    announcedCallKeys, sbnKey(sbn),
                    System.currentTimeMillis()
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

        val notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val doNotDisturb = try {
            notificationManager.currentInterruptionFilter >
                NotificationManager.INTERRUPTION_FILTER_ALL
        } catch (e: Exception) {
            false
        }
        val mediaVolumeZero =
            audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0

        val ignoreWords = Logic.parseIgnoreWords(Prefs.ignoreWords(this))
        // Call notifications hash on caller only: the body changes
        // as the call updates, and that must not defeat dedupe.
        val hash = if (isCallNotification) {
            listOf(packageName, "call", title).joinToString("|").hashCode()
        } else {
            listOf(packageName, title, body).joinToString("|").hashCode()
        }
        val audioMode = SpeakEngine.audioMode(this)
        // Repeat = really spoken inside the window, or the identical
        // notification is already speaking / queued right now.
        val isRepeat = Logic.isRepeat(
            hash, Prefs.spokenRecords(this), now, Logic.REPEAT_WINDOW_MS
        ) || SpeakEngine.isActiveHash(hash)
        val hasProgress =
            (extras?.getInt(Notification.EXTRA_PROGRESS_MAX, 0) ?: 0) > 0
        val isProgressLike = Logic.isProgressLike(
            isOngoing = sbn.isOngoing,
            category = notification.category,
            hasProgress = hasProgress
        )

        val input = Logic.Input(
            masterEnabled = Prefs.masterEnabled(this),
            appSelected = appSelected,
            isGroupSummary =
                (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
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
            inCall = Logic.isAnsweredCallAudioMode(audioMode),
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
            ringing = Logic.isRingingAudioMode(audioMode)
        )

        return SpeakDecision(
            title = title,
            body = body,
            appLabel = appLabel,
            isCallNotification = isCallNotification,
            alreadyAnnounced = alreadyAnnounced,
            hash = hash,
            reason = Logic.ignoreReason(input),
        )
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        if (notification.extras == null) return
        val packageName = sbn.packageName ?: return
        if (packageName == this.packageName) return

        // Only ticked apps are read or recorded. Unticked apps'
        // notification content is never stored in the history.
        // 岛不挑应用：岛开着时未勾选也要算共享判定给岛，
        // 但绝不进朗读历史。岛关着且未勾选零成本跳过。
        val appSelected = packageName in Prefs.selectedApps(this)
        val islandOn = runCatching { IslandController.canShow(this) }
            .getOrDefault(false)
        if (!islandOn) {
            // 岛开着但权限被撤销时借这条通知触发清理；岛关着零成本返回。
            runCatching { IslandController.checkPermissionAtEntry(this) }
        }
        if (!appSelected && !islandOn) return

        val decision = try {
            evaluateNotification(
                sbn, notification, packageName, appSelected,
            )
        } catch (e: Exception) {
            // 未勾选时判定只为岛算，异常只丢岛不拖朗读；
            // 已勾选是朗读原路径，异常照原样抛。
            if (appSelected) throw e
            return
        }
        val title = decision.title
        val body = decision.body
        val appLabel = decision.appLabel
        val isCallNotification = decision.isCallNotification
        val hash = decision.hash
        val now = System.currentTimeMillis()

        // Dust 岛转发（各走各的）：内容与 willSpeak 用上面同一份
        // 提取与判定。try/catch 隔离，岛异常绝不影响朗读。
        runCatching {
            // 断开后迟到的旧回调不转发给岛（朗读路径不变）。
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
        }

        if (!appSelected) return

        // 有新通知时清理：最近通知只保留 24 小时，超时的从存储
        // 里真正删掉。只在勾选应用的通知后做，且十分钟最多一次，
        // 不让每条通知都去扫一遍存储。
        val pruneNow = System.currentTimeMillis()
        if (pruneNow - lastPruneAt >= PRUNE_INTERVAL_MS) {
            lastPruneAt = pruneNow
            Prefs.pruneOldRecords(this)
        }

        if (decision.alreadyAnnounced) return

        val reason = decision.reason
        if (reason != null) {
            Prefs.addHistory(
                this,
                Prefs.HistoryEntry(now, appLabel, title, body, "没念：$reason")
            )
            return
        }

        val speech = if (isCallNotification) {
            // Announce who is calling, once, whatever the read mode.
            synchronized(announcedCallKeys) {
                announcedCallKeys[sbnKey(sbn)] = System.currentTimeMillis()
            }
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
        // Record the real outcome, not the intention: the entry
        // starts as queued and is rewritten when speaking finishes,
        // is stopped, or fails. Dedupe only counts finished speech.
        val historyId = Prefs.addHistory(
            this,
            Prefs.HistoryEntry(now, appLabel, title, body, "排队中")
        )
        val appContext = applicationContext
        SpeakEngine.speak(
            this, speech,
            dedupeHash = hash,
            isCallAnnouncement = isCallNotification,
            // 岛点按按通知 key 停朗读，显示与朗读对得上才停。
            notificationKey = sbnKey(sbn),
        ) { outcome ->
            when (outcome) {
                SpeakEngine.Outcome.DONE -> {
                    Prefs.recordSpoken(appContext, hash, System.currentTimeMillis())
                    Prefs.updateHistoryResult(appContext, historyId, "已朗读")
                }
                SpeakEngine.Outcome.STOPPED ->
                    Prefs.updateHistoryResult(appContext, historyId, "没念完：被停下")
                SpeakEngine.Outcome.FAILED ->
                    Prefs.updateHistoryResult(appContext, historyId, "没念成：语音引擎出错")
                SpeakEngine.Outcome.FAILED_NO_CHINESE_VOICE ->
                    Prefs.updateHistoryResult(
                        appContext, historyId,
                        "没念成：手机里没有可用的中文语音"
                    )
            }
        }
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
            activeNotifications?.any { other ->
                sbnKey(other) != sbnKey(sbn) &&
                    other.packageName == sbn.packageName &&
                    other.groupKey == sbn.groupKey &&
                    (other.notification.flags and
                        Notification.FLAG_GROUP_SUMMARY) == 0
            } ?: false
        } catch (e: Exception) {
            false
        }
    }

    private fun appLabel(packageName: String): String = try {
        val info = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(info).toString()
    } catch (e: Exception) {
        packageName
    }

    /**
     * Pull a title and body out of a notification, covering the styles chat
     * apps such as WeChat use: plain text, big text, inbox lines and the
     * messaging style with per-message sender and text.
     */
    private fun extractText(notification: Notification): Pair<String, String> {
        val extras = notification.extras ?: return "" to ""
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?.trim().orEmpty()
        var body = ""

        // Messaging style: speak the newest message. Chat apps such as
        // WeChat put each message in EXTRA_MESSAGES as a bundle with
        // sender and text entries.
        val messageBundles = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!messageBundles.isNullOrEmpty()) {
            val last = messageBundles.last() as? android.os.Bundle
            if (last != null) {
                val person = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    last.getParcelable<android.app.Person>("sender_person")
                } else {
                    null
                }
                val sender = person?.name?.toString()?.trim()
                    ?: last.getCharSequence("sender")?.toString()?.trim().orEmpty()
                val text = last.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (sender.isNotEmpty()) title = sender
                if (text.isNotEmpty()) body = text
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
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (!lines.isNullOrEmpty()) {
                body = lines.joinToString("，") { it.toString().trim() }
            }
        }
        if (body.isEmpty()) {
            body = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
                ?.trim().orEmpty()
        }
        if (title.isEmpty()) {
            title = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
                ?.trim().orEmpty()
        }
        return title to body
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
        // 移除一律转发给岛按 key 删（岛关着时内部零成本返回；
        // 权限撤销期间也要清抑制/已见，恢复后不弹旧条目）。
        runCatching {
            // key 为 null 也要转发兜底 key，岛上那条才删得掉。
            sbn?.let { IslandController.onNotificationRemoved(this, sbnKey(it)) }
            forwardMediaSessions()
        }
        // The call is over (answered, rejected or missed); a later
        // call reusing this key may announce again.
        if (sbn != null) {
            synchronized(announcedCallKeys) {
                announcedCallKeys.remove(sbnKey(sbn))
            }
        }
    }

    companion object {
        /** Keys of call notifications already announced (key ->
         *  when), so reposts of the same incoming call never
         *  announce twice. Entries expire after
         *  [Logic.ANNOUNCED_CALL_TTL_MS] and are pruned on
         *  reconnect, so a missed removal cannot block later
         *  calls forever. */
        private val announcedCallKeys: MutableMap<String, Long> =
            java.util.Collections.synchronizedMap(mutableMapOf())

        /** Last 24-hour history prune, throttled to 10 minutes. */
        @Volatile
        private var lastPruneAt = 0L
        private const val PRUNE_INTERVAL_MS = 10L * 60 * 1000

        private const val MAX_REBIND_ATTEMPTS = 5
        private const val REBIND_BASE_DELAY_MS = 2_000L

        /**
         * 监听代次：每次连上/断开/销毁都递增。岛的断开清理与
         * 重连对账都带当时代次排到主线程，执行前校验仍是最新
         * 代次才真正通知岛——快速断开重连时旧 post 作废，
         * 不清新状态、不拿旧活跃名单对账。控制器暂无带代次
         * API，先在 Speak 侧校验。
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
            }
        }

        /** Whether the system currently has this listener bound. */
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

        private val recoveryHandler = Handler(Looper.getMainLooper())
        @Volatile
        private var recoveryPending = false

        /**
         * Called every time the app is opened or returned to. Access
         * can be granted while the binding is dead (vendor ROMs kill
         * it), leaving the home screen looking normal but deaf.
         * First ask for a rebind; if still disconnected shortly
         * after, toggle the service component off and on, which
         * forces the system to bind it again.
         */
        fun ensureListenerConnected(context: Context) {
            val appContext = context.applicationContext
            val granted = NotificationManagerCompat
                .getEnabledListenerPackages(appContext)
                .contains(appContext.packageName)
            when (Logic.listenerRecovery(granted, isConnected, false)) {
                Logic.ListenerRecovery.NONE -> return
                Logic.ListenerRecovery.TOGGLE_COMPONENT -> Unit
                Logic.ListenerRecovery.REBIND -> Unit
            }
            if (recoveryPending) return
            recoveryPending = true
            val component = ComponentName(appContext, SpeakService::class.java)
            try {
                requestRebind(component)
            } catch (e: Exception) {
                // Fall through to the component toggle below.
            }
            recoveryHandler.postDelayed({
                recoveryPending = false
                val stillGranted = NotificationManagerCompat
                    .getEnabledListenerPackages(appContext)
                    .contains(appContext.packageName)
                if (Logic.listenerRecovery(
                        stillGranted, isConnected, rebindAlreadyTried = true
                    ) == Logic.ListenerRecovery.TOGGLE_COMPONENT
                ) {
                    try {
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
                        // Nothing more we can do from here; the guide
                        // dialog remains the manual way back.
                    }
                }
            }, REBIND_BASE_DELAY_MS)
        }
    }
}
