package com.dustan.skipread.speak

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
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
 * 勾选路径的分组汇总，岛转发是否延迟等子通知：正文只是
 * 计数（「3条新消息」）或为空、且子通知还没到的汇总，
 * 子通知可能还在路上，先弹汇总会与随后到的子通知重复
 * 弹。只延迟岛转发，朗读判定照常立即走；到期子通知
 * 已到就不转发汇总，仍无子通知则汇总作唯一载体照常弹。
 * 正文有真实内容的汇总走整条延迟（朗读+岛一起等），
 * 不在这里；已等过一轮、已有子通知、没内容可弹的
 * 都不延迟。
 */
fun shouldDeferTickedSummaryIslandForward(
    isGroupSummary: Boolean,
    summaryDelayed: Boolean,
    groupHasChildren: Boolean,
    hasContent: Boolean,
    body: String,
): Boolean = isGroupSummary && !summaryDelayed &&
    !groupHasChildren && hasContent &&
    !Logic.summaryHasRealContent(body)

/** 汇总岛转发到期动作：汇总已不在活跃名单不弹；
 *  子通知已到不弹汇总；还没子且轮次未满再等一轮
 *  （子通知可能超 2.5 秒才到）；轮满汇总作唯一载体弹。
 *  名单瞬时查不到（null）不等于已移除：先再等一轮；
 *  轮满仍查不到就丢弃，不拿可能已变/已移除的旧帖
 *  转发（内容可能已变，旧文比漏弹更误导）。 */
enum class SummaryForwardAction { Drop, WaitMore, Forward }

fun summaryForwardAction(
    summaryStillActive: Boolean?,
    groupHasChildren: Boolean,
    attempt: Int,
    maxAttempts: Int,
): SummaryForwardAction = when {
    summaryStillActive == false -> SummaryForwardAction.Drop
    groupHasChildren -> SummaryForwardAction.Drop
    attempt < maxAttempts -> SummaryForwardAction.WaitMore
    summaryStillActive == null -> SummaryForwardAction.Drop
    else -> SummaryForwardAction.Forward
}

/**
 * 子通知是否算这条汇总的子：近时间到的子直接算
 * （汇总前 10 秒内）。更早的旧子只在两种情况下算：
 * 这是已处理子通知之后的第一条汇总（极慢应用子先
 * 弹、汇总迟到，汇总只是同一内容的聚合），或汇总
 * 正文与上一条已处理汇总相同（重发）。汇总正文已
 * 变说明有新内容，旧子不误杀新汇总。有效时间取
 * 子通知 postTime / when / 最新消息时间的较大者，
 * 子通知被新消息更新时不因 postTime 旧被误判。
 */
fun groupChildCounts(
    childEffectiveTime: Long,
    summaryPostTime: Long,
    firstSummaryAfterHandledChild: Boolean = false,
    summaryUnchanged: Boolean = false,
): Boolean = childEffectiveTime >= summaryPostTime - 10_000L ||
    ((firstSummaryAfterHandledChild || summaryUnchanged) &&
        childEffectiveTime >= summaryPostTime - 120_000L)

/** 来电回放勿扰判定：有到达时记录按记录，没有才按此刻。 */
fun resolveReplayDndBlocked(
    recordedAtArrival: Boolean?,
    current: Boolean,
): Boolean = recordedAtArrival ?: current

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

    /** 同组已处理子/汇总的时刻与汇总正文（进程内）：
     *  区分极慢应用的迟到聚合汇总与带新内容的汇总，
     *  见 groupChildCounts。进程重启后为空，退回 10 秒窗。 */
    /** 子通知真念完 / 真弹过才记（朗读与岛分开）：
     *  被勿扰静音拦下没念没弹的子，不压迟到汇总。 */
    private val lastChildSpokenAtByGroup =
        mutableMapOf<String, Long>()
    private val lastChildPoppedAtByGroup =
        mutableMapOf<String, Long>()
    private val lastSummaryHandledAtByGroup =
        mutableMapOf<String, Long>()
    private val lastSummaryBodyByGroup =
        mutableMapOf<String, String>()

    private fun boundGroupMaps() {
        while (lastChildSpokenAtByGroup.size > 100) {
            lastChildSpokenAtByGroup.remove(
                lastChildSpokenAtByGroup.keys.first()
            )
        }
        while (lastChildPoppedAtByGroup.size > 100) {
            lastChildPoppedAtByGroup.remove(
                lastChildPoppedAtByGroup.keys.first()
            )
        }
        while (lastSummaryHandledAtByGroup.size > 100) {
            val oldest = lastSummaryHandledAtByGroup.keys.first()
            lastSummaryHandledAtByGroup.remove(oldest)
            lastSummaryBodyByGroup.remove(oldest)
        }
    }

    /** 同一条短信岛转发去重（默认应用与组件各发一条）。 */
    private val smsIslandForwardedAt = mutableMapOf<Int, Long>()
    // 岛短信转发登记：无盐内容哈希 -> (包名, 发布时间)，
    // 双包跨桶时靠它认出同一条。朗读侧同理一份。
    private val smsIslandForwardedFrom =
        mutableMapOf<Int, Pair<String, Long>>()
    private val smsSpokenFrom = mutableMapOf<Int, Pair<String, Long>>()
    private val seenPackageRecordedAt = mutableMapOf<String, Long>()
    private var defaultSmsCacheAt = 0L
    private var defaultSmsCache: String? = null

    /** 对账认已处理登记（Prefs 持久存，与历史分开）：
     *  正常送达处理过就登记，活跃名单里没登记的勾选
     *  通知判定监听绑着但收不到，补记补念。 */
    private var screenReceiver: BroadcastReceiver? = null

    /** 上一轮对账见到的勾选集合：新勾选应用的旧通知只
     *  种子登记不补念，不刷屏。连接时初始化。 */
    private var lastKnownSelected: Set<String>? = null

    /** 对账补念确定性失败次数：同一条失败 3 次登记放弃，
     *  不每分钟重试；念前失败不登记，前两次仍可补。 */
    private val reconcileFailures = mutableMapOf<String, Int>()

    /** 原始内容指纹：登记认指纹，更新带新内容指纹变，
     *  对账看得见漏掉的更新（不认已念过滤后的正文）。 */
    private fun rawFingerprint(notification: Notification): Int {
        val e = notification.extras
        val parts = mutableListOf(notification.category ?: "")
        if (e != null) {
            for (k in listOf(
                Notification.EXTRA_TITLE, Notification.EXTRA_TEXT,
                Notification.EXTRA_BIG_TEXT, Notification.EXTRA_SUB_TEXT,
                Notification.EXTRA_TITLE_BIG,
                Notification.EXTRA_CONVERSATION_TITLE,
            )) parts += e.getCharSequence(k)?.toString() ?: ""
            e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.forEach { parts += it.toString() }
            e.getParcelableArray(Notification.EXTRA_MESSAGES)
                ?.forEach { raw ->
                    val b = raw as? android.os.Bundle
                    if (b != null) {
                        parts += b.getCharSequence("sender")
                            ?.toString() ?: ""
                        // Person 是安卓 9（API 28）才有的类，
                        // 安卓 8（minSdk 26）不守卫直接引用
                        // 可能类加载失败；低版本该分量恒为
                        // 空串，与守卫前取不到时一致。
                        parts += if (
                            Build.VERSION.SDK_INT >=
                            Build.VERSION_CODES.P
                        ) {
                            b.getParcelable<android.app.Person>(
                                "sender_person",
                            )?.name?.toString() ?: ""
                        } else {
                            ""
                        }
                        parts += b.getCharSequence("text")
                            ?.toString() ?: ""
                        parts += b.getLong("time", 0L).toString()
                    }
                }
        }
        return Logic.contentFingerprint(parts)
    }

    private fun messageTimeMs(sbn: StatusBarNotification): Long {
        var msgTime = 0L
        sbn.notification?.extras
            ?.getParcelableArray(Notification.EXTRA_MESSAGES)
            ?.forEach { raw ->
                val b = raw as? android.os.Bundle
                if (b != null) {
                    msgTime = maxOf(msgTime, b.getLong("time", 0L))
                }
            }
        return msgTime
    }

    private fun effectiveTime(sbn: StatusBarNotification): Long =
        Logic.effectiveNotificationTime(
            sbn.postTime, sbn.notification?.`when` ?: 0L,
            messageTimeMs(sbn), System.currentTimeMillis(),
        )

    /** 补记/对账用：全未来时取最早未来分量，不按极旧
     *  永远补不上（见 Logic.catchUpNotificationTime）。 */
    private fun catchUpTime(sbn: StatusBarNotification): Long =
        Logic.catchUpNotificationTime(
            sbn.postTime, sbn.notification?.`when` ?: 0L,
            messageTimeMs(sbn), System.currentTimeMillis(),
        )

    private fun processedIdFor(sbn: StatusBarNotification): String =
        Logic.processedNotificationId(
            sbnKey(sbn), sbn.postTime,
            sbn.notification?.let { rawFingerprint(it) } ?: 0,
        )
    private val reconcileRunnable = object : Runnable {
        override fun run() {
            // 无条件续排：探活判聋/一轮失败都不掐断对账链，
            // 重连后链还在。
            handler.postDelayed(this, RECONCILE_INTERVAL_MS)
            if (!isConnected || instance !== this@SpeakService) return
            runCatching { reconcileMissed() }
                .onFailure { Log.w(TAG, "reconcile failed", it) }
        }
    }

    private fun defaultSmsPackage(): String? {
        val now = System.currentTimeMillis()
        if (now - defaultSmsCacheAt >= 60_000L) {
            defaultSmsCacheAt = now
            defaultSmsCache = runCatching {
                Telephony.Sms.getDefaultSmsPackage(this)
            }.getOrNull()
        }
        return defaultSmsCache
    }

    private fun isSelected(pkg: String, selected: Set<String>): Boolean =
        Logic.isSelectedWithSmsAlias(pkg, selected, defaultSmsPackage())

    /** 同一条短信只往岛转发一次：盐与朗读同一口径
     *  （多行已念次数/普通时间桶），双包跨桶再靠另一
     *  包 5 秒内发过同内容认出，不弹两遍；真第二条
     *  同文跨桶照常弹。 */
    private fun smsIslandFirstForward(
        title: String, body: String, salt: String,
        packageName: String, postTimeMs: Long,
    ): Boolean {
        val hash = Logic.smsDedupeHash(title, body, salt)
        val contentHash = Logic.smsDedupeHash(title, body)
        val now = System.currentTimeMillis()
        val last = smsIslandForwardedAt[hash] ?: 0L
        if (now - last < Logic.REPEAT_WINDOW_MS) return false
        val from = smsIslandForwardedFrom[contentHash]
        if (Logic.smsDualPackageRepeat(
                from?.first, from?.second ?: 0L,
                packageName, postTimeMs,
            )
        ) return false
        smsIslandForwardedAt[hash] = now
        smsIslandForwardedFrom[contentHash] = packageName to postTimeMs
        while (smsIslandForwardedAt.size > 50) {
            smsIslandForwardedAt.remove(smsIslandForwardedAt.keys.first())
        }
        while (smsIslandForwardedFrom.size > 50) {
            smsIslandForwardedFrom.remove(
                smsIslandForwardedFrom.keys.first(),
            )
        }
        return true
    }

    /** 短信盐（朗读与岛共用同一口径）。 */
    private fun smsSalt(
        pendingInboxSeen: Map<Int, Int>?, postTimeMs: Long,
        messageTimeMs: Long,
    ): String = when {
        pendingInboxSeen != null ->
            Logic.smsInboxDedupeSalt(pendingInboxSeen, postTimeMs)
        messageTimeMs == 0L -> Logic.smsPlainDedupeSalt(postTimeMs)
        else -> messageTimeMs.toString()
    }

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
        listenerConnectedAt = System.currentTimeMillis()
        lastDeliveryAt = listenerConnectedAt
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
                    // 勿扰档整批取一次，逐条按各自渠道事实
                    // 算 dndBlocked，来电回放与实时同口径。
                    val interruptionFilter =
                        currentInterruptionFilter()
                    activeNotifications?.map { sbn ->
                        val n = sbn.notification
                        val seedExtracted = if (n != null) extractText(n, sbnKey(sbn)) else Extracted("", "")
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
                            dndBlocked = resolveReplayDndBlocked(
                                com.dustan.skipread.island
                                    .IslandPrefs.callDndDecision(
                                        this, sbnKey(sbn),
                                    ),
                                dndBlockedFor(
                                    sbn, n, interruptionFilter
                                ),
                            ),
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
                // 同 provider 口径：整批取一次勿扰档，
                // 逐条算 dndBlocked 供来电回放判定。
                val interruptionFilter = currentInterruptionFilter()
                activeSeeds = active.map { sbn ->
                    val n = sbn.notification
                    val seedExtracted = if (n != null) extractText(n, sbnKey(sbn)) else Extracted("", "")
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
                        dndBlocked = resolveReplayDndBlocked(
                            com.dustan.skipread.island
                                .IslandPrefs.callDndDecision(
                                    this, sbnKey(sbn),
                                ),
                            dndBlockedFor(
                                sbn, n, interruptionFilter
                            ),
                        ),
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
        // 对账种子与定时/亮屏对账：绑着但收不到时，
        // 别的通知送达会掩盖漏掉的那条，靠对账补。
        runCatching {
            handler.removeCallbacks(reconcileRunnable)
            handler.postDelayed(reconcileRunnable, RECONCILE_INTERVAL_MS)
            if (screenReceiver == null) {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: android.content.Context?, i: Intent?) {
                        if (isConnected && instance === this@SpeakService &&
                            System.currentTimeMillis() -
                            lastReconcileAttemptAt >= 10_000L
                        ) {
                            handler.post {
                                runCatching { reconcileMissed() }
                                    .onFailure {
                                        Log.w(TAG, "screen reconcile failed", it)
                                    }
                            }
                        }
                    }
                }
                registerReceiver(receiver, IntentFilter().apply {
                    addAction(Intent.ACTION_USER_PRESENT)
                    addAction(Intent.ACTION_SCREEN_ON)
                })
                screenReceiver = receiver
            }
        }.onFailure { Log.w(TAG, "reconcile setup failed", it) }
        // 断开期间新勾选判定：拿持久存的上次观察勾选
        // 对比，连接时直接覆盖内存值会把新勾选吞掉、
        // 重连补记批量补念旧通知。先捕获旧值传给补记，
        // 再把当前勾选存为新的观察值。
        val persistedKnownSelected = Prefs.knownSelectedApps(this)
        lastKnownSelected = Prefs.selectedApps(this)
        runCatching {
            Prefs.setKnownSelectedApps(this, Prefs.selectedApps(this))
        }
        // 旧格式已念行迁移：活跃的补上发布时间续用，
        // 不活跃的随后修剪；迁移后旧格式不再被读到，
        // 同 key 新帖相同内容不被旧记录吞掉。
        activeSbns?.let { active ->
            runCatching {
                Prefs.migrateInboxSeenLines(
                    this,
                    active.associate { sbnKey(it) to it.postTime },
                )
            }
        }
        activeKeys?.let { keys ->
            runCatching { Prefs.pruneInboxSeenLines(this, keys) }
        }
        val missed = activeSbns
        if (missed != null) {
            handler.post {
                // 指纹迁移先于补记：同 key 同发布时间旧
                // 登记续期新指纹只登记不补，升级第一轮
                // 不把活跃旧通知全判漏收刷屏。
                // 迁移失败本轮跳过补记（旧指纹会把活跃旧
                // 通知全判漏收刷屏），种子登记照跑，下一
                // 轮对账再迁。
                val migrated = runCatching {
                    migrateProcessedFingerprints(missed)
                }.onFailure {
                    Log.w(TAG, "fingerprint migration failed", it)
                }.isSuccess
                if (migrated) {
                    runCatching {
                        catchUpMissed(
                            missed, lastAliveBeforeConnect,
                            persistedKnownSelected,
                        )
                    }.onFailure { Log.e(TAG, "catch-up failed", it) }
                }
                // 补记跑完再把仍活跃的勾选通知登记已处理：
                // 连接前就挂着的旧通知不补念，之后对账也不
                // 把它们当漏收。登记与历史分开，删历史不重念。
                runCatching {
                    val selectedNow = Prefs.selectedApps(this)
                    Prefs.markProcessedNotifications(
                        this,
                        missed.filter { sbn ->
                            val pkg = sbn.packageName
                            // 发布时间在未来的不种子登记：
                            // 登记了对账永远补不上，留给时钟
                            // 走过发布时间后的对账。
                            pkg != null && pkg != packageName &&
                                sbn.postTime <=
                                System.currentTimeMillis() &&
                                isSelected(pkg, selectedNow)
                        }.map { processedIdFor(it) },
                    )
                }.onFailure { Log.w(TAG, "processed seed failed", it) }
            }
        }
    }

    /**
     * Reconnect catch-up: active notifications from ticked apps
     * that arrived while the listener was away are recorded and,
     * when the rules allow, spoken. Already-recorded or stale
     * ones are skipped, newest ten at most, oldest first.
     */
    /**
     * 定时/亮屏对账：活跃名单里勾选应用的通知，指纹没
     * 种子过、历史里也没有、且不太旧，判定监听漏收，
     * 走补记路径补念（历史去重防重复）。顺带给活跃
     * 来电续期勿扰记录，长通话不因一小时过期翻案。
     */
    /** 指纹扩字段升级迁移（只跑一次，版本门在 Prefs）：
     *  活跃勾选通知同 key 同发布时间已有旧登记的，
     *  续期成新指纹登记只登记不补念。活跃名单没拿到
     *  时不调用、不打版本门，下一轮对账再迁。 */
    private fun migrateProcessedFingerprints(
        active: List<StatusBarNotification>,
    ) {
        if (Prefs.processedFingerprintVersion(this) >= 1) return
        // 首连活跃名单为空不烧版本门：名单真拿到（非空）
        // 才迁移并打门，空名单下一轮对账再迁。
        if (active.isEmpty()) return
        val selected = Prefs.selectedApps(this)
        val migrateIds = Logic.fingerprintMigrationIds(
            Prefs.processedNotificationIds(this),
            active.filter { sbn ->
                val pkg = sbn.packageName
                pkg != null && pkg != packageName &&
                    isSelected(pkg, selected)
            }.mapNotNull { sbn ->
                // 逐条隔离：一条指纹算抛错只跳过它，不中止
                // 整轮迁移/补记。
                runCatching {
                    Triple(
                        sbnKey(sbn), sbn.postTime,
                        sbn.notification?.let { rawFingerprint(it) } ?: 0,
                    )
                }.onFailure {
                    Log.w(TAG, "fingerprint item failed", it)
                }.getOrNull()
            },
        )
        if (migrateIds.isNotEmpty()) {
            Prefs.markProcessedNotifications(this, migrateIds)
            Log.w(
                TAG,
                "fingerprint migration renewed=" + migrateIds.size,
            )
        }
        Prefs.setProcessedFingerprintVersion(this, 1)
    }

    private fun reconcileMissed() {
        // 尝试戳只管亮屏节流；成功戳只在整轮跑完且
        // 没有单条失败才打，确定性抛错/单条失败时
        // 探活能判聋走恢复，不静默全聋。
        lastReconcileAttemptAt = System.currentTimeMillis()
        if (!isConnected || instance !== this) return
        val active = activeNotifications ?: return
        // 连接时名单没拿到、迁移没跑成的话，对账第一
        // 轮先迁再判漏收，不批量误判刷屏。迁移抛错不
        // 中止整轮：本轮只做新勾选种子，不判漏收，下
        // 一轮再迁。
        val migrated = runCatching {
            migrateProcessedFingerprints(active.toList())
        }.onFailure {
            Log.w(TAG, "reconcile fingerprint migration failed", it)
        }.isSuccess
        val now = System.currentTimeMillis()
        val selected = Prefs.selectedApps(this)
        // 新勾选应用：活跃旧通知只种子登记不补念。
        val known = lastKnownSelected ?: Prefs.knownSelectedApps(this)
        val newlySelected = if (known == null) {
            emptySet()
        } else {
            selected - known
        }
        lastKnownSelected = selected
        runCatching { Prefs.setKnownSelectedApps(this, selected) }
        if (newlySelected.isNotEmpty()) {
            runCatching {
                Prefs.markProcessedNotifications(
                    this,
                    active.filter { sbn ->
                        val pkg = sbn.packageName
                        pkg != null && Logic.isNewlySelectedWithSmsAlias(
                            pkg, newlySelected, defaultSmsPackage(),
                        )
                    }.map { processedIdFor(it) },
                )
            }
        }
        if (!migrated) return
        var processedIds = Prefs.processedNotificationIds(this)
        val candidates = mutableListOf<StatusBarNotification>()
        // 活跃已登记通知每轮续期：长活不被 300 封顶挤出
        // 后被对账当漏收重念；续期同时清同 key 旧指纹。
        val renewIds = mutableListOf<String>()
        for (sbn in active) {
            val pkg = sbn.packageName ?: continue
            if (pkg == packageName) continue
            val notification = sbn.notification ?: continue
            if (Logic.isCallCategory(notification.category)) {
                runCatching {
                    com.dustan.skipread.island.IslandPrefs
                        .recordCallDndDecision(
                            this, sbnKey(sbn), sbn.postTime,
                            dndBlockedFor(
                                sbn, notification,
                                currentInterruptionFilter(),
                            ),
                        )
                }
            }
            if (!isSelected(pkg, selected)) continue
            if (Logic.isNewlySelectedWithSmsAlias(
                    pkg, newlySelected, defaultSmsPackage(),
                )
            ) continue
            // 延迟汇总等子通知中：不抢补念，进程被杀后
            // 登记里没有它，下一轮对账自然补上。
            if (sbnKey(sbn) in pendingSummaries) continue
            val processedId = processedIdFor(sbn)
            val fingerprint = sbn.notification
                ?.let { rawFingerprint(it) } ?: 0
            val registered = Logic.isProcessedRegistered(
                processedIds, sbnKey(sbn), sbn.postTime, fingerprint,
            )
            if (registered) {
                renewIds += processedId
                continue
            }
            if (Logic.shouldReconcileMissed(
                    catchUpTime(sbn), now,
                    keyAlreadySeen = false,
                    alreadyRecorded = false,
                )
            ) {
                candidates += sbn
                processedIds = processedIds + processedId
            }
        }
        if (renewIds.isNotEmpty()) {
            runCatching {
                Prefs.markProcessedNotifications(this, renewIds)
            }
        }
        // 封顶最新 10 条：更旧的登记放弃，不逐条刷屏，
        // 也不留到下一轮继续补。
        val capped = candidates
            .sortedBy { catchUpTime(it) }
            .takeLast(Logic.CATCH_UP_MAX_ITEMS)
        val dropped = candidates - capped.toSet()
        if (dropped.isNotEmpty()) {
            runCatching {
                Prefs.markProcessedNotifications(
                    this, dropped.map { processedIdFor(it) },
                )
            }
        }
        var itemFailures = 0
        for (sbn in capped) {
            val processedId = processedIdFor(sbn)
            Log.w(
                TAG,
                "reconcile missed notification pkg=" + sbn.packageName,
            )
            runCatching { handleNotificationPosted(sbn, catchUp = true) }
                .onFailure {
                    itemFailures++
                    Log.e(TAG, "reconcile item failed", it)
                    val fails = (reconcileFailures[processedId] ?: 0) + 1
                    reconcileFailures[processedId] = fails
                    if (fails >= 3) {
                        reconcileFailures.remove(processedId)
                        runCatching {
                            Prefs.markProcessedNotifications(
                                this, listOf(processedId),
                            )
                        }
                    }
                }
        }
        // 部分失败不打成功戳：探活不被假成功蒙住。
        // 单条确定性失败 3 次登记放弃，之后整轮恢复
        // 打戳；期间探活判聋走重连，连接种子登记该
        // 条，不刷屏。
        if (itemFailures == 0) {
            lastReconcileAt = System.currentTimeMillis()
        } else {
            Log.w(
                TAG,
                "reconcile partial failure items=" + itemFailures,
            )
        }
    }

    private fun catchUpMissed(
        active: List<StatusBarNotification>,
        lastAliveBeforeConnect: Long,
        persistedKnownSelected: Set<String>? = null,
    ) {
        if (!isConnected) return
        val now = System.currentTimeMillis()
        val selected = Prefs.selectedApps(this)
        // 断开期间新勾选的应用：旧通知只种子登记（连
        // 接后种子登记覆盖它们）不批量补念，与对账新
        // 勾选口径一致，短信别名双向都算。持久值没有
        // （升级首连）不判新勾选，保持原补记口径。
        val newlySelected = if (persistedKnownSelected == null) {
            emptySet()
        } else {
            selected - persistedKnownSelected
        }
        // Dedupe BEFORE the newest-ten cap: already-recorded items
        // must not crowd unrecorded missed ones out of the cap.
        // Extraction here is a peek only (watermark commits after
        // the real decision in handleNotificationPosted, which
        // re-checks history as well).
        val candidates = active
            .filter { sbn ->
                val pkg = sbn.packageName
                pkg != null && pkg != packageName && isSelected(pkg, selected) &&
                    !Logic.isNewlySelectedWithSmsAlias(
                        pkg, newlySelected, defaultSmsPackage(),
                    ) &&
                    Logic.shouldCatchUp(
                        catchUpTime(sbn), lastAliveBeforeConnect, now,
                        alreadyRecorded = false
                    )
            }
            .sortedWith(compareBy({ it.postTime }, { sbnKey(it) }))
            .filter { sbn ->
                !Logic.isProcessedRegistered(
                    Prefs.processedNotificationIds(this),
                    sbnKey(sbn), sbn.postTime,
                    sbn.notification?.let { rawFingerprint(it) } ?: 0,
                )
            }
        val droppedCount =
            (candidates.size - Logic.CATCH_UP_MAX_ITEMS).coerceAtLeast(0)
        val capped = candidates.takeLast(Logic.CATCH_UP_MAX_ITEMS)
        if (droppedCount > 0) {
            // 封顶丢弃留痕：被挤掉的补记在历史里明说，
            // 不静默消失。
            val dropped = candidates.dropLast(Logic.CATCH_UP_MAX_ITEMS)
            for (sbn in dropped) {
                runCatching {
                    val pkg = sbn.packageName ?: return@runCatching
                    val extracted = extractText(
                        sbn.notification ?: return@runCatching,
                        sbnKey(sbn),
                    )
                    Prefs.addHistory(
                        this,
                        Prefs.HistoryEntry(
                            sbn.postTime, appLabel(pkg),
                            extracted.title, extracted.body,
                            "没念：断开期间通知太多，补记封顶" +
                                Logic.CATCH_UP_MAX_ITEMS + "条",
                        ),
                    )
                    Prefs.markProcessedNotifications(
                        this, listOf(processedIdFor(sbn)),
                    )
                }
            }
            Log.w(TAG, "catch-up capped, dropped=" + droppedCount)
        }
        for (sbn in capped) {
            runCatching { handleNotificationPosted(sbn, catchUp = true) }
                .onFailure { Log.e(TAG, "catch-up item failed", it) }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(reconcileRunnable)
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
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
        handler.removeCallbacks(reconcileRunnable)
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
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
        val matchesInterruptionFilter: Boolean,
        val voipIncoming: Boolean,
        val ringing: Boolean,
        /** Messaging watermark from extraction; committed only
         *  after this decision exists, never during extraction. */
        val pendingMessagingSeen: Logic.MessagingSeen?,
        val pendingInboxSeen: Map<Int, Int>?,
        /** False for a MessagingStyle post with no new message:
         *  title stays for island/history, nothing is spoken. */
        val hasFresh: Boolean,
        /** Island filters, same facts the speak decision used:
         *  group summary with children pops via the children,
         *  DND-blocked does not pop (bypass/match already in). */
        val groupHasChildren: Boolean,
        val groupHasChildrenIsland: Boolean,
        val dndBlocked: Boolean,
        /** 去重盐：岛转发短信与朗读同一口径。 */
        val dedupeSalt: String,
    )

    /** Channel facts from the listener ranking, when available:
     *  (importance, channel may bypass DND, ranking matches the
     *  current interruption filter). Bypass and matches stay
     *  separate facts; folding them together widened the DND
     *  whitelist (a matches=true under one filter was reused as
     *  bypass under another, e.g. total silence). */
    private fun channelFacts(
        sbn: StatusBarNotification
    ): Triple<Int, Boolean, Boolean> {
        val unknown = Triple(Logic.IMPORTANCE_UNSPECIFIED, false, false)
        return try {
            val rankingMap = currentRanking ?: return unknown
            val ranking = NotificationListenerService.Ranking()
            if (!rankingMap.getRanking(sbn.key, ranking)) return unknown
            val channel = ranking.channel
            Triple(
                channel?.importance ?: Logic.IMPORTANCE_UNSPECIFIED,
                channel?.canBypassDnd() ?: false,
                ranking.matchesInterruptionFilter()
            )
        } catch (e: Exception) {
            Log.w(TAG, "ranking lookup failed", e)
            unknown
        }
    }

    /** 当前勿扰过滤档；查不到按全放行，不误拦。 */
    private fun currentInterruptionFilter(): Int = try {
        val notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
        notificationManager.currentInterruptionFilter
    } catch (e: Exception) {
        Log.w(TAG, "interruption filter lookup failed", e)
        Logic.FILTER_ALL
    }

    /**
     * 一条通知此刻是否被勿扰拦下：渠道绕过/过滤匹配与
     * 通知到达判定同一口径（Logic.dndBlocks）。活跃种子
     * 构造时用它算 dndBlocked，来电回放被拦不 offer。
     */
    private fun dndBlockedFor(
        sbn: StatusBarNotification,
        notification: Notification?,
        interruptionFilter: Int,
    ): Boolean {
        val (channelImportance, canBypassDnd, matchesFilter) =
            channelFacts(sbn)
        return Logic.dndBlocks(
            interruptionFilter, canBypassDnd,
            channelImportance, notification?.category,
            matchesInterruptionFilter = matchesFilter
        )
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
        val extracted = extractText(notification, sbnKey(sbn), sbn.postTime)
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

        val (channelImportance, canBypassDnd, matchesFilter) =
            channelFacts(sbn)
        val interruptionFilter = currentInterruptionFilter()
        val doNotDisturb = Logic.dndBlocks(
            interruptionFilter, canBypassDnd,
            channelImportance, notification.category,
            matchesInterruptionFilter = matchesFilter
        )
        val mediaVolumeZero = Logic.mediaVolumeBlocks(
            audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0,
            bluetoothOutputActive(audio)
        )

        val ignoreWords = Logic.parseIgnoreWords(Prefs.ignoreWords(this))
        // Dedupe identity includes the notification key (and the
        // newest chat message time), so the same text in a
        // different notification is not killed as a repeat.
        // 同一条短信默认应用与系统组件各发一条时，
        // 去重身份只认标题正文，同一条只念一次。
        // 多行盐（字符串）：发布时间加已念次数，新相同
        // 内容/移除重发不被 30 秒重复窗口误拦。短信双包
        // 盐带 5 秒时间桶（两包差几毫秒同桶），同一条
        // 短信只念一次，划掉后真第二条同文跨桶照常念；
        // 普通短信无会话时间时同理走时间桶盐。
        val isSmsAlias = Logic.isSmsAliasPackage(
            packageName, defaultSmsPackage(),
        )
        val dedupeSalt = when {
            isSmsAlias -> smsSalt(
                extracted.pendingInboxSeen, sbn.postTime,
                extracted.messageTimeMs,
            )
            extracted.pendingInboxSeen != null ->
                Logic.inboxDedupeSalt(
                    sbn.postTime, extracted.pendingInboxSeen,
                )
            else -> extracted.messageTimeMs.toString()
        }
        val hash = if (isSmsAlias) {
            Logic.smsDedupeHash(title, body, dedupeSalt)
        } else {
            Logic.dedupeHash(
                packageName, sbnKey(sbn), title, body, dedupeSalt,
            )
        }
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
        // 双包跨桶：另一包 5 秒内发过同内容，盐不同也
        // 算重复；同包真第二条不拦。登记在判定后（不
        // 管念没念，双包第二条的判定靠它）。
        val smsContentHash =
            if (isSmsAlias) Logic.smsDedupeHash(title, body) else null
        val smsDualRepeat = smsContentHash != null &&
            Logic.smsDualPackageRepeat(
                smsSpokenFrom[smsContentHash]?.first,
                smsSpokenFrom[smsContentHash]?.second ?: 0L,
                packageName, sbn.postTime,
            )
        if (smsContentHash != null && !smsDualRepeat) {
            smsSpokenFrom[smsContentHash] = packageName to sbn.postTime
            while (smsSpokenFrom.size > 50) {
                smsSpokenFrom.remove(smsSpokenFrom.keys.first())
            }
        }
        val isRepeat = !isCallNotification && (smsDualRepeat ||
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
        val groupHasChildren = groupHasChildren(sbn, notification)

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
            // No fresh message: the conversation title alone is
            // not content, in either read mode. It still shows
            // on the island and in history; it is just not read.
            hasContent = extracted.hasFresh &&
                (title.isNotBlank() || body.isNotBlank() ||
                    Prefs.readMode(this) == 1),
            isProgressLike = isProgressLike,
            groupHasChildren = groupHasChildren,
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
            matchesInterruptionFilter = matchesFilter,
            voipIncoming = voipIncoming,
            ringing = ringing,
            pendingMessagingSeen = extracted.pendingMessagingSeen,
            pendingInboxSeen = extracted.pendingInboxSeen,
            hasFresh = extracted.hasFresh,
            groupHasChildren = groupHasChildren,
            groupHasChildrenIsland = groupHasChildren(
                sbn, notification, purpose = GroupPurpose.ISLAND,
            ),
            dndBlocked = doNotDisturb,
            dedupeSalt = dedupeSalt,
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
        sbn: StatusBarNotification,
        packageName: String,
        title: String,
        body: String,
        category: String?,
        channelImportance: Int,
        canBypassDnd: Boolean,
        matchesInterruptionFilter: Boolean,
        isCallNotification: Boolean
    ): String? {
        // Channel/category facts are re-read fresh, not the values
        // captured at enqueue: the user may have silenced the
        // channel, revoked its DND bypass, or the notification
        // may have been updated while this item waited. Fall back
        // to the captured values only when the notification is no
        // longer active/ranked (removal normally drops it first).
        var freshCategory = category
        var freshImportance = channelImportance
        var freshBypass = canBypassDnd
        var freshMatches = matchesInterruptionFilter
        runCatching {
            val active = activeNotifications?.firstOrNull {
                sbnKey(it) == sbnKey(sbn)
            }
            if (active != null) {
                freshCategory = active.notification?.category
                val facts = channelFacts(active)
                if (facts.first != Logic.IMPORTANCE_UNSPECIFIED) {
                    freshImportance = facts.first
                    freshBypass = facts.second
                    freshMatches = facts.third
                }
            }
        }.onFailure { Log.w(TAG, "recheck fresh facts failed", it) }
        val calendar = Calendar.getInstance()
        val minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60 +
            calendar.get(Calendar.MINUTE)
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val interruptionFilter = currentInterruptionFilter()
        val input = Logic.Input(
            masterEnabled = Prefs.masterEnabled(this),
            appSelected = isSelected(packageName, Prefs.selectedApps(this)),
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
                interruptionFilter, freshBypass,
                freshImportance, freshCategory,
                matchesInterruptionFilter = freshMatches
            ),
            dndNoSpeak = Prefs.dndNoSpeak(this),
            isCallNotification = isCallNotification,
            ringing = false,
            silentChannel = Logic.isSilentChannel(freshImportance)
        )
        return Logic.ignoreReason(input)
    }

    /**
     * Fresh VoIP-incoming judgement for a queued announcement,
     * re-read from the live notification at the moment speaking
     * would start (and polled while it speaks): chronometer,
     * full-screen intent and age as they are NOW, not as they
     * were at enqueue. Answered meanwhile -- timer showing,
     * full-screen intent gone, notification gone or too old --
     * returns false and the announcement is dropped/stopped
     * instead of being read into the call. Any lookup failure
     * fails closed the same way.
     */
    private fun voipStillIncoming(notificationKey: String): Boolean =
        try {
            val active = activeNotifications?.firstOrNull {
                sbnKey(it) == notificationKey
            }
            val notification = active?.notification
            Logic.shouldSpeakVoipAnnouncement(
                audioMode = SpeakEngine.audioMode(this),
                activeCallNotificationPresent = active != null &&
                    Logic.isCallCategory(notification?.category),
                usesChronometer = notification?.extras?.getBoolean(
                    Notification.EXTRA_SHOW_CHRONOMETER, false
                ) ?: false,
                hasFullScreenIntent =
                    notification?.fullScreenIntent != null,
                notificationAgeMs = if (active != null) {
                    System.currentTimeMillis() - active.postTime
                } else {
                    Long.MAX_VALUE
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "voip recheck failed", e)
            false
        }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        lastDeliveryAt = System.currentTimeMillis()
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
                    isSelected(pkg, Prefs.selectedApps(this))
                ) {
                    val extracted = runCatching {
                        extractText(
                            posted.notification, sbnKey(posted)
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

    /**
     * Unticked island forward: extraction plus the same island
     * filter facts the ticked decision carries (group children,
     * silent channel, DND), read fresh at forward time so a
     * delayed summary recheck judges the current state. A group
     * summary with children is not forwarded at all; the
     * children pop themselves.
     */
    /**
     * 岛转发，静音渠道/勿扰事实在转发这一刻现读：延迟
     * 转发到期时按当前状态判定，不用排队时的旧事实。
     */
    private fun forwardIslandWithFreshFacts(
        sbn: StatusBarNotification,
        notification: Notification,
        title: String,
        body: String,
        appLabel: String,
        willSpeak: Boolean,
        groupHasChildren: Boolean,
        onShown: (() -> Unit)? = null,
    ) {
        val (channelImportance, canBypassDnd, matchesFilter) =
            channelFacts(sbn)
        IslandController.onNotification(
            this, sbn,
            title = title,
            body = body,
            appLabel = appLabel,
            willSpeak = willSpeak,
            groupHasChildren = groupHasChildren,
            silentChannel = Logic.isSilentChannel(channelImportance),
            dndBlocked = Logic.dndBlocks(
                currentInterruptionFilter(), canBypassDnd,
                channelImportance, notification.category,
                matchesInterruptionFilter = matchesFilter
            ),
            onShown = onShown,
        )
    }

    /** 子通知真弹过才记（汇总宽窗岛侧判定用）。 */
    private fun recordChildPopped(sbn: StatusBarNotification) {
        if (sbn.groupKey == null) return
        val n = sbn.notification ?: return
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        lastChildPoppedAtByGroup[
            sbn.packageName + "|" + sbn.groupKey
        ] = System.currentTimeMillis()
        boundGroupMaps()
    }

    private fun forwardUntickedToIsland(
        sbn: StatusBarNotification,
        notification: Notification,
        packageName: String,
        childFlags: Pair<Boolean, Boolean>? = null
    ) {
        val groupHasChildren = groupHasChildren(
            sbn, notification, childFlags, GroupPurpose.ISLAND,
        )
        val isGroupSummary =
            (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (isGroupSummary && groupHasChildren) return
        val extracted = extractText(
            notification, sbnKey(sbn), sbn.postTime,
        )
        if (Logic.isSmsAliasPackage(packageName, defaultSmsPackage()) &&
            !smsIslandFirstForward(
                extracted.title, extracted.body,
                smsSalt(
                    extracted.pendingInboxSeen, sbn.postTime,
                    extracted.messageTimeMs,
                ),
                packageName, sbn.postTime,
            )
        ) return
        forwardIslandWithFreshFacts(
            sbn, notification,
            title = extracted.title,
            body = extracted.body,
            appLabel = appLabel(packageName),
            willSpeak = false,
            groupHasChildren = groupHasChildren,
            onShown = { recordChildPopped(sbn) },
        )
    }

    /**
     * 勾选的计数/空正文汇总：只延迟岛转发等子通知，
     * 朗读已按原判定立即走。到期子通知已到就不转发
     * （子通知自己弹），仍无子通知则汇总作唯一载体
     * 照常弹；声波标记按到期时是否真在念/排队算，
     * 念完了不挂假声波。同 key 新帖/移除会取消这份
     * 待转发（pendingSummaries 同一登记表）。
     */
    /** 汇总是否还在活跃通知名单；名单查不到返回 null
     *  表示未知（再等一轮），名单里确无此条才是不在。 */
    private fun summaryStillActive(
        sbn: StatusBarNotification,
    ): Boolean? = runCatching {
        activeNotifications?.any { it.key == sbn.key }
    }.getOrNull()

    private fun scheduleDelayedTickedSummaryIsland(
        sbn: StatusBarNotification,
        notification: Notification,
        decision: SpeakDecision,
        attempt: Int = 1,
        childFlags: Pair<Boolean, Boolean>? = null
    ) {
        val key = sbnKey(sbn)
        pendingSummaries.remove(key)?.let {
            handler.removeCallbacks(it)
        }
        val runnable = Runnable {
            pendingSummaries.remove(key)
            runCatching {
                when (summaryForwardAction(
                    summaryStillActive(sbn),
                    groupHasChildren(
                        sbn, notification, childFlags,
                        GroupPurpose.ISLAND,
                    ),
                    attempt, SUMMARY_MAX_ATTEMPTS,
                )) {
                    SummaryForwardAction.Drop -> Unit
                    SummaryForwardAction.WaitMore ->
                        scheduleDelayedTickedSummaryIsland(
                            sbn, notification, decision,
                            attempt + 1, childFlags,
                        )
                    SummaryForwardAction.Forward -> if (
                        isConnected && instance === this &&
                        IslandController.canShow(this)
                    ) {
                    forwardIslandWithFreshFacts(
                        sbn, notification,
                        title = decision.title,
                        body = decision.body,
                        appLabel = decision.appLabel,
                        willSpeak = decision.reason == null &&
                            !decision.alreadyAnnounced &&
                            SpeakEngine.isActiveHash(decision.hash),
                        groupHasChildren = false,
                    )
                        forwardMediaSessions()
                    }
                }
            }.onFailure {
                Log.w(
                    TAG,
                    "delayed ticked summary island forward failed",
                    it
                )
            }
        }
        pendingSummaries[key] = runnable
        handler.postDelayed(runnable, SUMMARY_DELAY_MS)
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
        runCatching {
            val nowSeen = System.currentTimeMillis()
            if (nowSeen - (seenPackageRecordedAt[packageName] ?: 0L) >=
                3_600_000L
            ) {
                seenPackageRecordedAt[packageName] = nowSeen
                Prefs.recordSeenNotificationPackage(this, packageName)
            }
        }
        // 首见记判定，通话更新续期不翻案（merge 保证）。
        if (!catchUp &&
            Logic.isCallCategory(notification.category)
        ) {
            runCatching {
                com.dustan.skipread.island.IslandPrefs
                    .recordCallDndDecision(
                        this, sbnKey(sbn), sbn.postTime,
                        dndBlockedFor(
                            sbn, notification,
                            currentInterruptionFilter(),
                        ),
                    )
            }.onFailure {
                Log.w(TAG, "call dnd decision record failed", it)
            }
        }

        val selected = Prefs.selectedApps(this)
        val appSelected = isSelected(packageName, selected)
        val islandOn = runCatching { IslandController.canShow(this) }
            .getOrDefault(false)
        if (!islandOn) {
            runCatching { IslandController.checkPermissionAtEntry(this) }
            // 岛关着时同 key 更新取消待延迟转发：7.5 秒内
            // 重开岛不弹旧文，旧延迟不留到重开后补弹。
            pendingSummaries.remove(sbnKey(sbn))?.let {
                handler.removeCallbacks(it)
            }
        }
        val groupId = packageName + "|" + (sbn.groupKey ?: "")
        if (!appSelected) {
            // Unticked: never stored, never spoken. Two cheap
            // things only: a throttled package-mismatch diagnostic
            // (same label as a ticked app / default SMS package),
            // and, when the island is on, title/body extraction
            // plus the island filter facts for display. The full
            // speak decision is not run for unticked apps
            // (willSpeak is always false for them), so the main
            // thread does no heavy judging here.
            runCatching { maybeRecordPackageDiagnostic(packageName, selected) }
                .onFailure { Log.w(TAG, "package diagnostic failed", it) }
            if (islandOn && isConnected && instance === this) {
                runCatching {
                    // Group summary with no children yet: wait
                    // briefly like the ticked path, children may
                    // still be on their way. At recheck, children
                    // present means they pop themselves and the
                    // summary is not forwarded; still none means
                    // the summary is the only carrier and pops.
                    val isGroupSummary = (notification.flags and
                        Notification.FLAG_GROUP_SUMMARY) != 0
                    val childFlags = if (isGroupSummary) {
                        summaryChildFlags(
                            sbn, notification, GroupPurpose.ISLAND,
                        )
                    } else {
                        null
                    }
                    if (isGroupSummary && !catchUp &&
                        !groupHasChildren(
                            sbn, notification, childFlags,
                            GroupPurpose.ISLAND,
                        )
                    ) {
                        val key = sbnKey(sbn)
                        pendingSummaries.remove(key)?.let {
                            handler.removeCallbacks(it)
                        }
                        lateinit var runnable: Runnable
                        var attempt = 1
                        runnable = Runnable {
                            pendingSummaries.remove(key)
                            runCatching {
                                when (summaryForwardAction(
                                    summaryStillActive(sbn),
                                    groupHasChildren(
                                        sbn, notification,
                                        childFlags, GroupPurpose.ISLAND,
                                    ),
                                    attempt, SUMMARY_MAX_ATTEMPTS,
                                )) {
                                    SummaryForwardAction.Drop ->
                                        Unit
                                    SummaryForwardAction.WaitMore -> {
                                        attempt++
                                        pendingSummaries[key] =
                                            runnable
                                        handler.postDelayed(
                                            runnable,
                                            SUMMARY_DELAY_MS,
                                        )
                                    }
                                    SummaryForwardAction.Forward ->
                                        if (isConnected &&
                                            instance === this &&
                                            IslandController
                                                .canShow(this)
                                        ) {
                                            forwardUntickedToIsland(
                                                sbn, notification,
                                                packageName, childFlags
                                            )
                                            forwardMediaSessions()
                                        }
                                }
                            }.onFailure {
                                Log.w(
                                    TAG,
                                    "delayed unticked summary " +
                                        "island forward failed",
                                    it
                                )
                            }
                        }
                        pendingSummaries[key] = runnable
                        handler.postDelayed(runnable, SUMMARY_DELAY_MS)
                    } else {
                        forwardUntickedToIsland(
                            sbn, notification, packageName,
                            childFlags
                        )
                    }
                    if (isGroupSummary && !catchUp &&
                        sbn.groupKey != null
                    ) {
                        lastSummaryHandledAtByGroup[groupId] =
                            System.currentTimeMillis()
                        lastSummaryBodyByGroup[groupId] =
                            extractText(notification, sbnKey(sbn)).body
                        boundGroupMaps()
                    }
                    forwardMediaSessions()
                }.onFailure { Log.w(TAG, "island forward failed", it) }
            }
            return
        }

        // Group summary with real content: wait for child
        // notifications, up to the same rounds as the island
        // paths (2.5s x 3). One round was not enough: a child
        // arriving at 2.5-7.5s spoke itself after the summary
        // had already spoken, repeating the content. Children
        // arriving speak themselves and the summary is then
        // skipped; if no child carries the content, the summary
        // speaks it instead of both sides losing it. Every
        // round re-reads the fresh summary from the active
        // list, so content changed meanwhile (with or without
        // a repost) is judged on the fresh text, not the peek.
        // A transiently unreadable active list waits another
        // round instead of dropping the summary unread; only
        // a list that is readable and no longer holds the
        // summary drops it.
        val isGroupSummary =
            (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (isGroupSummary && !catchUp && !summaryDelayed) {
            val peek = extractText(notification, sbnKey(sbn))
            if (Logic.summaryHasRealContent(peek.body)) {
                val key = sbnKey(sbn)
                pendingSummaries.remove(key)?.let {
                    handler.removeCallbacks(it)
                }
                lateinit var runnable: Runnable
                var attempt = 1
                runnable = Runnable {
                    pendingSummaries.remove(key)
                    runCatching {
                        if (!isConnected || instance !== this) {
                            return@runCatching
                        }
                        val active = activeNotifications
                        val fresh = active
                            ?.firstOrNull { it.key == sbn.key }
                        when {
                            fresh != null &&
                                groupHasChildren(
                                    fresh,
                                    fresh.notification
                                        ?: notification,
                                ) ->
                                // 子已到：走正常判定，汇总被
                                // 跳过并留记录，子自己念/弹。
                                handleNotificationPosted(
                                    fresh, catchUp = false,
                                    summaryDelayed = true
                                )
                            attempt < SUMMARY_MAX_ATTEMPTS &&
                                (active == null ||
                                    (fresh != null &&
                                        summaryStillWaitingForChild(
                                            fresh,
                                        ))) -> {
                                attempt++
                                pendingSummaries[key] = runnable
                                handler.postDelayed(
                                    runnable, SUMMARY_DELAY_MS,
                                )
                            }
                            fresh != null ->
                                handleNotificationPosted(
                                    fresh, catchUp = false,
                                    summaryDelayed = true
                                )
                            active == null ->
                                // Rounds exhausted and the list
                                // is still unreadable: drop the
                                // stale post instead of judging
                                // possibly-changed old content,
                                // and leave a history trace.
                                Prefs.addHistory(
                                    this,
                                    Prefs.HistoryEntry(
                                        System.currentTimeMillis(),
                                        appLabel(packageName),
                                        peek.title, peek.body,
                                        "没念：活跃通知名单查不到，汇总已丢弃"
                                    )
                                )
                            else -> Unit
                        }
                    }.onFailure {
                        Log.e(TAG, "delayed summary failed", it)
                    }
                }
                pendingSummaries[key] = runnable
                handler.postDelayed(runnable, SUMMARY_DELAY_MS)
                // 不登记已处理：进程被杀后对账还能补漏；
                // 延迟期间对账见 pendingSummaries 跳过不抢。
                return
            }
        }

        val decision = evaluateNotification(
            sbn, notification, packageName, appSelected = true
        )
        // Judged: only now advance the messaging watermark. An
        // extraction that never reached a decision (peek, island
        // seed, unticked app, exception above) consumes nothing.
        decision.pendingMessagingSeen?.let {
            commitMessagingSeen(sbnKey(sbn), it)
        }
        // 已念行等判定结果再提交：勿扰/静音拦下没念的
        // 不记已念，之后更新还能念。
        val title = decision.title
        val body = decision.body
        val appLabel = decision.appLabel
        val isCallNotification = decision.isCallNotification
        val hash = decision.hash
        val now = System.currentTimeMillis()
        val entryAt = if (catchUp) sbn.postTime else now

        // Catch-up must not record or speak what was already
        // handled: the processed registry decides, not history,
        // so clearing history never resurrects old posts and
        // no extra no-new-message entry is produced.
        val processedId = processedIdFor(sbn)
        if (catchUp && Logic.isProcessedRegistered(
                Prefs.processedNotificationIds(this),
                sbnKey(sbn), sbn.postTime,
                notification.let { rawFingerprint(it) },
            )
        ) {
            return
        }
        // 正常送达/补记判定完成即登记已处理（念不念都算
        // 处理过），对账不再靠历史猜。
        Prefs.markProcessedNotifications(this, listOf(processedId))

        // Dust 岛转发（各走各的）：同一份提取与判定，隔离失败。
        // 补记的旧通知不转发，岛重连对账已种子化。
        // 计数/空正文汇总且子通知未到：只延迟岛转发等
        // 子通知（与未勾选路径同口径），朗读照常立即走，
        // 不先弹汇总再弹子通知重复一遍。
        if (!catchUp) {
            runCatching {
                if (islandOn && isConnected && instance === this) {
                    if (shouldDeferTickedSummaryIslandForward(
                            isGroupSummary = isGroupSummary,
                            summaryDelayed = summaryDelayed,
                            groupHasChildren =
                                decision.groupHasChildrenIsland,
                            hasContent = title.isNotBlank() ||
                                body.isNotBlank(),
                            body = body,
                        )
                    ) {
                        scheduleDelayedTickedSummaryIsland(
                            sbn, notification, decision,
                            childFlags = summaryChildFlags(
                                sbn, notification, GroupPurpose.ISLAND,
                            ),
                        )
                    } else {
                        // 立即转发取代同 key 待延迟转发，
                        // 旧延迟到点不重复弹/不弹旧文。
                        pendingSummaries.remove(sbnKey(sbn))?.let {
                            handler.removeCallbacks(it)
                        }
                        if (!Logic.isSmsAliasPackage(
                                packageName, defaultSmsPackage(),
                            ) || smsIslandFirstForward(
                                title, body, decision.dedupeSalt,
                                packageName, sbn.postTime,
                            )
                        ) {
                            IslandController.onNotification(
                                this, sbn,
                                title = title,
                                body = body,
                                appLabel = appLabel,
                                willSpeak = decision.reason == null &&
                                    !decision.alreadyAnnounced,
                                groupHasChildren =
                                    decision.groupHasChildrenIsland,
                                silentChannel = Logic.isSilentChannel(
                                    decision.channelImportance
                                ),
                                dndBlocked = decision.dndBlocked,
                                onShown = { recordChildPopped(sbn) },
                            )
                        }
                    }
                    forwardMediaSessions()
                }
            }.onFailure { Log.w(TAG, "island forward failed", it) }
        }

        if (isGroupSummary && !catchUp &&
            sbn.groupKey != null
        ) {
            lastSummaryHandledAtByGroup[groupId] =
                System.currentTimeMillis()
            lastSummaryBodyByGroup[groupId] = decision.body
            boundGroupMaps()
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

        // A no-fresh-message post reaches here as "没有可念的
        // 内容"; name it plainly in history. The watermark was
        // already committed above and the island already got
        // the title, so skipping speech loses nothing.
        val reason = if (!decision.hasFresh &&
            decision.reason == "没有可念的内容"
        ) {
            "没有新消息"
        } else {
            decision.reason
        }
        val heldForCall = reason != null &&
            decision.reasonWithoutCall == null &&
            (reason == "通话中" || reason == "响铃中")
        if (reason == null || heldForCall) {
            decision.pendingInboxSeen?.let {
                Prefs.commitInboxSeenLines(
                    this, sbnKey(sbn), it, sbn.postTime,
                )
            }
        }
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
            // Policy only: this item may be held for a call. The
            // 15-minute expiry tier is earned only if the call
            // gate really holds it (engine marks actuallyHeld).
            holdForCall = true,
            // Not the frozen enqueue verdict: the engine re-asks
            // this at speak start (and while speaking), so a
            // VoIP call answered in the queue is not announced.
            voipIncomingRecheck = if (isCallNotification) {
                { voipStillIncoming(key) }
            } else {
                null
            },
            recheck = {
                // Call announcements recheck too: master switch,
                // quiet hours, DND, silent/vibrate and volume may
                // all have changed while it waited to ring through
                // the queue. Ringing itself is not rechecked here
                // (engine gates it); the call exemption from the
                // silent-channel rule stays in ignoreReason.
                recheckReason(
                    sbn, packageName, title, body, decision.category,
                    decision.channelImportance,
                    decision.canBypassDnd,
                    decision.matchesInterruptionFilter,
                    isCallNotification
                )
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
                    if (!isGroupSummary && sbn.groupKey != null) {
                        lastChildSpokenAtByGroup[groupId] =
                            System.currentTimeMillis()
                        boundGroupMaps()
                    }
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
                "包名 $packageName 未勾选，这个应用的通知不会朗读" +
                    "（同一包一小时只记一次）",
                "没念：勾选的不是这个应用",
                packageName = packageName,
            )
        )
    }

    /**
     * True when this group summary has single child notifications
     * alongside it. The children carry the real content, so the
     * summary would only repeat them.
     */
    /** 旧子是否算数的两面旗：已处理子之后的第一条
     *  汇总、汇总正文与上一条相同。必须在记录本条
     *  汇总之前算，延迟复查用算好的旗，不重算。 */
    enum class GroupPurpose { SPEAK, ISLAND }

    private fun summaryChildFlags(
        sbn: StatusBarNotification,
        notification: Notification,
        purpose: GroupPurpose = GroupPurpose.SPEAK,
    ): Pair<Boolean, Boolean> {
        val groupId = sbn.packageName + "|" +
            (sbn.groupKey ?: "")
        val summaryBody =
            extractText(notification, sbnKey(sbn)).body
        // 宽窗只认真念完（朗读）/真弹过（岛）的子，
        // 被拦下没念没弹的子不压迟到汇总。
        val lastChildAt = when (purpose) {
            GroupPurpose.SPEAK -> lastChildSpokenAtByGroup[groupId]
            GroupPurpose.ISLAND -> lastChildPoppedAtByGroup[groupId]
        } ?: 0L
        val lastSummaryAt =
            lastSummaryHandledAtByGroup[groupId] ?: 0L
        return (lastChildAt > 0L &&
            lastChildAt > lastSummaryAt) to
            (summaryBody.isNotBlank() &&
                lastSummaryBodyByGroup[groupId] == summaryBody)
    }

    private fun groupHasChildren(
        sbn: StatusBarNotification,
        notification: Notification,
        childFlags: Pair<Boolean, Boolean>? = null,
        purpose: GroupPurpose = GroupPurpose.SPEAK,
    ): Boolean {
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0) {
            return false
        }
        return try {
            val (firstAfterChild, unchanged) = childFlags
                ?: summaryChildFlags(sbn, notification, purpose)
            activeNotifications?.any { other ->
                if (sbnKey(other) == sbnKey(sbn) ||
                    other.packageName != sbn.packageName ||
                    other.groupKey != sbn.groupKey ||
                    (other.notification.flags and
                        Notification.FLAG_GROUP_SUMMARY) != 0
                ) {
                    false
                } else {
                    // 子时间过滤未来分量：when 在明天的旧
                    // 子不能永远算新子，误杀新汇总不念不弹。
                    val effective = Logic.effectiveNotificationTime(
                        other.postTime,
                        other.notification.`when`,
                        extractText(
                            other.notification, sbnKey(other),
                        ).messageTimeMs,
                        System.currentTimeMillis(),
                    )
                    groupChildCounts(
                        effective, sbn.postTime,
                        firstAfterChild, unchanged,
                    )
                }
            } ?: false
        } catch (e: Exception) {
            Log.w(TAG, "group children lookup failed", e)
            false
        }
    }

    /** 延迟中的真实内容汇总是否还要继续等子通知：
     *  仍是分组汇总且正文仍有真实内容才等；内容已变
     *  成计数/空正文或不再是汇总，立即按新内容判定，
     *  不白等满轮次。 */
    private fun summaryStillWaitingForChild(
        fresh: StatusBarNotification,
    ): Boolean {
        val n = fresh.notification ?: return false
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) == 0) {
            return false
        }
        return Logic.summaryHasRealContent(
            extractText(n, sbnKey(fresh)).body,
        )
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
        val messageTimeMs: Long = 0L,
        /** Watermark this extraction computed; the caller commits
         *  it only after the speak decision, never here. */
        val pendingMessagingSeen: Logic.MessagingSeen? = null,
        /** InboxStyle 已念行哈希，判定后才提交。 */
        val pendingInboxSeen: Map<Int, Int>? = null,
        /** MessagingStyle only: false when no message is new.
         *  Everything else always has fresh content to judge. */
        val hasFresh: Boolean = true
    )

    /**
     * Pull title/body out of a notification: MessagingStyle (every
     * new message, group name as title, own messages skipped),
     * InboxStyle lines, big text, plain text. Messaging seen-state
     * is tracked per notification key so an updated conversation
     * speaks only the messages that are actually new. Extraction
     * itself never advances the watermark: it returns the pending
     * value and the decision path commits it after judging, so a
     * peek / island seed / unticked-app extraction / failed
     * decision cannot consume messages nobody judged.
     */
    /**
     * Commit a judged messaging watermark. Never regresses: an
     * older pending value committing late cannot rewind the
     * watermark and resurrect handled messages; same-time counts
     * merge by max so same-millisecond copies stay counted.
     */
    private fun commitMessagingSeen(
        notificationKey: String,
        pending: Logic.MessagingSeen
    ) {
        synchronized(messagingSeen) {
            val current = messagingSeen[notificationKey]
            messagingSeen[notificationKey] = when {
                current == null || pending.timeMs > current.timeMs ->
                    pending
                pending.timeMs < current.timeMs -> current
                else -> Logic.MessagingSeen(
                    current.timeMs,
                    (current.countsAtTime.keys + pending.countsAtTime.keys)
                        .associateWith { id ->
                            maxOf(
                                current.countsAtTime[id] ?: 0,
                                pending.countsAtTime[id] ?: 0
                            )
                        },
                    (current.futureCounts.keys + pending.futureCounts.keys)
                        .associateWith { id ->
                            maxOf(
                                current.futureCounts[id] ?: 0,
                                pending.futureCounts[id] ?: 0
                            )
                        }
                )
            }
            // Bound the map; oldest entries go first.
            while (messagingSeen.size > 100) {
                messagingSeen.remove(messagingSeen.keys.first())
            }
        }
    }

    private fun extractText(
        notification: Notification,
        notificationKey: String,
        postTimeMs: Long = 0L
    ): Extracted {
        val extras = notification.extras ?: return Extracted("", "")
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?.trim().orEmpty()
        var body = ""
        var messageTimeMs = 0L
        var pendingMessagingSeen: Logic.MessagingSeen? = null
        var pendingInboxSeen: Map<Int, Int>? = null
        var hasFresh = true
        // MessagingStyle present: its (possibly empty) result is
        // final. Falling back to EXTRA_TEXT / big text / lines
        // resurrects exactly what MessagingStyle filtered out --
        // own sent messages and already-seen old messages, which
        // EXTRA_TEXT usually mirrors as the latest line.
        var messagingStylePresent = false

        val messageBundles = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!messageBundles.isNullOrEmpty()) {
            messagingStylePresent = true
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
                    messagingSeen[notificationKey]
                }
                val composed = Logic.composeMessaging(
                    conversationTitle = conversationTitle.ifEmpty { title },
                    isGroup = isGroup,
                    messages = messages,
                    lastSeen = lastSeen,
                    nowMs = System.currentTimeMillis()
                )
                if (composed.title.isNotEmpty()) title = composed.title
                body = composed.body
                messageTimeMs = composed.seen.timeMs
                pendingMessagingSeen = composed.seen
                hasFresh = composed.hasFresh
            }
        }

        var inboxLinesPresent = false
        if (body.isEmpty() && !messagingStylePresent) {
            // InboxStyle 多行：只念没念过的新行，最新行
            // （与 EXTRA_TEXT 相同者）排最前不被截断，
            // 旧行不重复念。行全念过则无新内容，不回退
            // BIG_TEXT/EXTRA_TEXT 复活旧行。
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (!lines.isNullOrEmpty()) {
                inboxLinesPresent = true
                val extraText = extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString().orEmpty()
                val (freshLines, allHashes) = Logic.inboxLinesToSpeak(
                    lines.map { it.toString() }, extraText,
                    Prefs.inboxSeenLineCounts(
                        this, notificationKey, postTimeMs,
                    ),
                )
                body = freshLines.joinToString("；")
                pendingInboxSeen = allHashes
                hasFresh = freshLines.isNotEmpty()
            }
        }
        if (body.isEmpty() && !messagingStylePresent && !inboxLinesPresent) {
            body = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?.trim().orEmpty()
        }
        if (body.isEmpty() && !messagingStylePresent && !inboxLinesPresent) {
            body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.trim().orEmpty()
        }
        if (body.isEmpty() && !messagingStylePresent && !inboxLinesPresent) {
            body = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
                ?.trim().orEmpty()
        }
        if (title.isEmpty()) {
            title = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
                ?.trim().orEmpty()
        }
        return Extracted(
            title, body, messageTimeMs, pendingMessagingSeen,
            pendingInboxSeen, hasFresh,
        )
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
        lastDeliveryAt = System.currentTimeMillis()
        // 移除一律转发给岛按 key 删（岛关着时内部零成本返回；
        // 权限撤销期间也要清抑制/已见，恢复后不弹旧条目）。
        runCatching {
            sbn?.let { IslandController.onNotificationRemoved(this, sbnKey(it)) }
            forwardMediaSessions()
        }.onFailure { Log.w(TAG, "island removal forward failed", it) }
        if (sbn != null) {
            val key = sbnKey(sbn)
            // 划掉/点开/应用自取消/划掉整组（reason 12）：排队的
            // 这条不念，正在念的停下，来电已播报键与聊天水位一并
            // 清掉，下一通同 key 来电/新会话照常念。
            // reason 13 分组优化只是系统把不可见成员收起来，
            // 通知还会回来：不清键、不清水平、不摘队列，否则
            // 重发时同一通来电重复播报、旧聊天重复念。
            if (Logic.shouldDropOnRemoval(reason)) {
                pendingSummaries.remove(key)?.let {
                    handler.removeCallbacks(it)
                }
                // 挂断清理来电首见勿扰记录，下一通同 key
                // 按当时勿扰重新判定，不沿用上一通。
                runCatching {
                    com.dustan.skipread.island.IslandPrefs
                        .clearCallDndDecision(this, key)
                }
                runCatching {
                    SpeakEngine.dropForNotification(key, "通知已划掉")
                }.onFailure { Log.w(TAG, "drop on removal failed", it) }
                synchronized(announcedCallKeys) {
                    announcedCallKeys.remove(key)
                    pendingCallKeys.remove(key)
                }
                synchronized(messagingSeen) { messagingSeen.remove(key) }
                // 多行已念行随通知移除清掉，下一条同 key
                // 新通知相同内容照常念。
                runCatching { Prefs.clearInboxSeenLines(this, key) }
            }
        }
    }

    companion object {
        private const val TAG = "DustSkipSpeak"
        private const val SUMMARY_DELAY_MS = 2_500L
        private const val RECONCILE_INTERVAL_MS = Logic.RECONCILE_INTERVAL_MS
        private const val SUMMARY_MAX_ATTEMPTS = 3

        /** Keys of call notifications whose announcement finished
         *  (key -> when). Written only on DONE, so a failed or
         *  stopped announcement can retry on repost. */
        private val announcedCallKeys: MutableMap<String, Long> =
            java.util.Collections.synchronizedMap(mutableMapOf())

        /** Call announcements queued/speaking right now. */
        private val pendingCallKeys: MutableMap<String, Long> =
            java.util.Collections.synchronizedMap(mutableMapOf())

        /** Chat seen watermark per notification key (time plus
         *  same-millisecond identity counts, see Logic). */
        private val messagingSeen: MutableMap<String, Logic.MessagingSeen> =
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

        @Volatile
        private var listenerConnectedAt = 0L

        @Volatile
        private var lastDeliveryAt = 0L

        /** 上一轮对账成功时刻：探活判聋不掐对账链。
         *  只在整轮跑完打戳，抛错不刷新。 */
        @Volatile
        private var lastReconcileAt = 0L

        /** 上一轮对账尝试时刻：只管亮屏广播节流。 */
        @Volatile
        private var lastReconcileAttemptAt = 0L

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
                val active = service.activeNotifications
                if (active == null) {
                    false
                } else {
                    // 投递活性：绑着但回调不送达也算死了，
                    // 清标记走恢复阶梯重绑。
                    val newest = active.maxOfOrNull { it.postTime } ?: 0L
                    val deaf = Logic.isListenerDeaf(
                        listenerConnectedAt, lastDeliveryAt, newest,
                        lastReconcileAt, System.currentTimeMillis(),
                    )
                    if (deaf) {
                        Log.w(
                            TAG,
                            "listener bound but deaf: newest=" + newest +
                                " lastDelivery=" + lastDeliveryAt,
                        )
                    }
                    !deaf
                }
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

        /** A ladder is already climbing. Re-opening the app must
         *  not restart it at attempt 0 every resume, or repeated
         *  resumes keep it from ever reaching the toggle rung. */
        @Volatile
        private var recoveryInProgress = false

        @Synchronized
        private fun cancelRecovery() {
            recoveryGeneration += 1
            recoveryInProgress = false
        }

        /**
         * Start the ladder only when none is climbing. A
         * disconnect landing mid-ladder (each failed rebind can
         * produce one) used to restart at attempt 0 every time,
         * so the backoff never grew, the toggle rung was never
         * reached and give-up never happened. The running
         * ladder keeps its attempt across disconnects and runs
         * to its end; a fresh ladder starts only after it
         * finished (connected / gave up / not granted).
         */
        @Synchronized
        private fun startRecovery(context: Context) {
            val attempt = Logic.recoveryStartAttempt(recoveryInProgress)
                ?: return
            val generation = ++recoveryGeneration
            recoveryInProgress = true
            scheduleRecoveryStep(
                context.applicationContext, attempt, generation
            )
        }

        private fun scheduleRecoveryStep(
            appContext: Context,
            attempt: Int,
            generation: Int
        ) {
            if (generation != recoveryGeneration) return
            if (probeAlive()) {
                recoveryInProgress = false
                return
            }
            val granted = NotificationManagerCompat
                .getEnabledListenerPackages(appContext)
                .contains(appContext.packageName)
            if (!granted) {
                Log.w(TAG, "listener recovery: access not granted")
                recoveryInProgress = false
                return
            }
            when (Logic.recoveryStep(attempt)) {
                Logic.RecoveryStep.GIVE_UP -> {
                    Log.e(TAG, "listener recovery gave up after $attempt tries")
                    // Next app open / boot may start a fresh ladder.
                    recoveryInProgress = false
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
                if (probeAlive()) {
                    recoveryInProgress = false
                    return@postDelayed
                }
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
            if (recoveryInProgress) return
            startRecovery(appContext)
        }
    }
}
