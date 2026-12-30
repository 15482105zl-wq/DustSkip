package com.dustan.skipread.speak

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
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

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onListenerConnected() {
        instance = this
        // 岛充电接收器提前注册（岛关着时内部直接返回，不影响朗读）。
        runCatching { IslandController.ensureStarted(this) }
        rebindAttempts = 0
        isConnected = true
        // Calls that ended while disconnected are forgotten, so
        // their keys cannot block a later announcement.
        runCatching {
            val activeKeys = activeNotifications
                ?.map { it.key }?.toSet() ?: emptySet()
            // Prune-and-replace under the same lock as every other
            // announcedCallKeys access, so a notification posted or
            // removed concurrently cannot be lost or resurrected.
            synchronized(announcedCallKeys) {
                val pruned = Logic.pruneAnnouncedCallKeys(
                    announcedCallKeys, activeKeys,
                    System.currentTimeMillis()
                )
                announcedCallKeys.clear()
                announcedCallKeys.putAll(pruned)
            }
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
        if (instance === this) instance = null
        isConnected = false
        _isRunning.value = false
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
            try {
                requestRebind(ComponentName(appContext, SpeakService::class.java))
            } catch (e: Exception) {
                // Access revoked in the meantime; the guide dialog in
                // the app is the way back.
            }
        }, delay)
    }

    /**
     * 岛的声波标记要说真话：勾选且总开关开还不够，安静时段、
     * 静音不念、勿扰不念、亮屏不念拦下时岛显静音标记不显声波。
     * 只做低成本子集（不查去重/忽略词/音量），异常一律算不念。
     */
    private fun islandWillSpeak(packageName: String): Boolean {
        return try {
            if (packageName !in Prefs.selectedApps(this)) return false
            if (!Prefs.masterEnabled(this)) return false
            if (Prefs.quietEnabled(this)) {
                val calendar = Calendar.getInstance()
                val minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60 +
                    calendar.get(Calendar.MINUTE)
                if (Logic.inQuietTime(
                        minuteOfDay, Prefs.quietStart(this), Prefs.quietEnd(this),
                    )
                ) return false
            }
            if (Prefs.silentNoSpeak(this)) {
                val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                if (audio.ringerMode == AudioManager.RINGER_MODE_SILENT ||
                    audio.ringerMode == AudioManager.RINGER_MODE_VIBRATE
                ) return false
            }
            if (Prefs.dndNoSpeak(this)) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager
                val dnd = try {
                    nm.currentInterruptionFilter >
                        NotificationManager.INTERRUPTION_FILTER_ALL
                } catch (e: Exception) {
                    false
                }
                if (dnd) return false
            }
            if (!Prefs.screenOnSpeak(this)) {
                val power = getSystemService(Context.POWER_SERVICE) as PowerManager
                val keyguard = getSystemService(Context.KEYGUARD_SERVICE)
                    as KeyguardManager
                if (power.isInteractive && !keyguard.isKeyguardLocked) return false
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val extras = notification.extras ?: return
        val packageName = sbn.packageName ?: return
        if (packageName == this.packageName) return

        // Dust 岛转发（各走各的）：岛看通知栏真有新消息就弹，
        // 不挑应用；willSpeak 只是交叉标记。try/catch 隔离，
        // 岛异常绝不影响朗读。过滤在 IslandLogic。
        // 入口先 canShow：岛关着或没悬浮窗权限时不算 willSpeak、
        // 不查媒体会话，零成本跳过。
        runCatching {
            if (IslandController.canShow(this)) {
                IslandController.onNotification(
                    this, sbn,
                    willSpeak = islandWillSpeak(packageName),
                )
                forwardMediaSessions()
            }
        }

        // Only ticked apps are read or recorded. Unticked apps'
        // notification content is never stored in the history.
        if (packageName !in Prefs.selectedApps(this)) return

        // 有新通知时清理：最近通知只保留 24 小时，超时的从存储
        // 里真正删掉。只在勾选应用的通知后做，且十分钟最多一次，
        // 不让每条通知都去扫一遍存储。
        val pruneNow = System.currentTimeMillis()
        if (pruneNow - lastPruneAt >= PRUNE_INTERVAL_MS) {
            lastPruneAt = pruneNow
            Prefs.pruneOldRecords(this)
        }

        val isCallNotification = Logic.isCallCategory(notification.category)
        // One announcement per incoming call: the same call
        // notification is reposted as it updates (timer, buttons),
        // and those updates must not announce again. The key is
        // remembered once an announcement is accepted and forgotten
        // when the notification goes away.
        val alreadyAnnounced = isCallNotification &&
            synchronized(announcedCallKeys) {
                Logic.isCallAnnounced(
                    announcedCallKeys, sbn.key,
                    System.currentTimeMillis()
                )
            }
        if (alreadyAnnounced) return

        val appLabel = appLabel(packageName)
        val (title, body) = extractText(notification)
        val now = System.currentTimeMillis()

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
        val hasProgress = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0
        val isProgressLike = Logic.isProgressLike(
            isOngoing = sbn.isOngoing,
            category = notification.category,
            hasProgress = hasProgress
        )

        val input = Logic.Input(
            masterEnabled = Prefs.masterEnabled(this),
            appSelected = packageName in Prefs.selectedApps(this),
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

        val reason = Logic.ignoreReason(input)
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
                announcedCallKeys[sbn.key] = System.currentTimeMillis()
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
            isCallAnnouncement = isCallNotification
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
                other.key != sbn.key &&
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

    /** 听歌常驻：活跃媒体会话转发给岛，隔离失败。 */
    private fun forwardMediaSessions() {
        if (!IslandController.canShow(this)) return
        runCatching {
            val manager = getSystemService(
                android.media.session.MediaSessionManager::class.java
            ) ?: return
            val sessions = manager.getActiveSessions(
                ComponentName(this, SpeakService::class.java)
            ) ?: emptyList()
            IslandController.onMediaSessions(this, sessions)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // 岛开着才转发移除（按 key 删岛）和媒体会话；关着零成本。
        runCatching {
            if (IslandController.canShow(this)) {
                sbn?.key?.let { IslandController.onNotificationRemoved(this, it) }
                forwardMediaSessions()
            }
        }
        // The call is over (answered, rejected or missed); a later
        // call reusing this key may announce again.
        if (sbn != null) {
            synchronized(announcedCallKeys) {
                announcedCallKeys.remove(sbn.key)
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
