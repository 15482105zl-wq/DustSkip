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
import com.dustan.skipread.island.IslandPrefs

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
 * 一条已排队/正在念的通知待提交登记：已处理、聊天水位、
 * 多行已念行、短信双包去重都先占位不落账，真念完（或
 * 用户停下、终局放弃）才提交；临时拦截/排队失败/引擎
 * 失败回滚占位，对账还能重试，不永久丢。占位同时挡住
 * 同一条的重复入队与双包第二条。
 */
private data class PendingRegistration(
    val processedId: String,
    val notificationKey: String,
    val groupId: String,
    val isGroupSummary: Boolean,
    val pendingMessagingSeen: Logic.MessagingSeen?,
    val pendingInboxSeen: Map<Int, Int>?,
    val postTimeMs: Long,
    val smsContentHash: Int?,
    val smsIdentityHash: Int? = null,
    val packageName: String,
    val failureCount: Int,
    val historyId: String,
    /** 汇总判定那一刻算数子通知的登记身份快照：汇总
     *  念完只标快照内的子，念时新到的子不被吞。 */
    val snapshotChildIds: List<String> = emptyList(),
    /** 收尾只跑一次：引擎同步回调后又抛错、结果回调
     *  重复到，都不二次提交/回滚。 */
    var finished: Boolean = false,
)

/** 短信双包占位（朗读侧）：另一包同内容先 hold 住，
 *  第一包真念成提交去重、失败回滚后第二包对账重试。 */
private data class SmsSpeakPending(
    val packageName: String,
    val postTimeMs: Long,
    val processedId: String,
    val identityHash: Int? = null,
    /** 无盐内容哈希：占位按登记身份分槽存放（真第二条
     *  同文不顶掉第一条的占位），双包判定按内容扫描。 */
    val contentHash: Int,
)

/** 短信双包占位（岛侧）：真显示才提交去重；没显示回滚，
 *  被 hold 住的另一包靠 [retry] 立刻再转发，不等对账
 *  （对账不转发岛）。 */
private class SmsIslandPending(
    val packageName: String,
    val postTimeMs: Long,
    val saltHash: Int,
    val identityHash: Int? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    /** Resolves this entry as not-shown (cap eviction /
     *  expiry); set once the gate exists. */
    var resolveNotShown: (() -> Unit)? = null,
    /** 无盐内容哈希：占位按盐分槽（真第二条同文不顶掉
     *  第一条），双包判定按内容扫描全部占位。 */
    val contentHash: Int,
    /** Island event key this copy was forwarded as: expiry
     *  asks the island whether that event is still queued /
     *  showing before resolving not-shown, so a long lock
     *  screen queue cannot expire the placeholder and let
     *  the held copy pop the same text a second time. */
    val eventKey: String,
    /** Held-back copies' retries + shown/not-shown state:
     *  every held copy keeps its own retry, and a late
     *  true display still registers (see Logic). */
    val entry: Logic.SmsIslandPendingEntry =
        Logic.SmsIslandPendingEntry(),
)

// 临时拦截/失败抑制登记用 Logic.SuppressedAttemptRecord：
// 对账每轮重新判定（拦截解除就念），同一条只留一条历史
// 原地更新；限量持久化在 Prefs，进程被杀重启恢复。

/** 等子通知念完结果的合并汇总：子真念完汇总跳过，
 *  子被拦/失败汇总照念；带等待起始时刻，对账发现
 *  等太久/子已不在队就重判，不靠触发永不到。 */
private data class WaitingSummary(
    val sbn: StatusBarNotification,
    val groupId: String,
    val sinceMs: Long,
)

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
     *  被勿扰静音拦下没念没弹的子，不压迟到汇总。
     *  朗读侧按子登记身份逐条记（绑指纹/时间），同组
     *  没念过的子不被念过的子连带压掉汇总。 */
    private val spokenChildrenByGroup =
        mutableMapOf<String, MutableMap<String, Logic.SpokenChildRecord>>()
    private val lastChildPoppedAtByGroup =
        mutableMapOf<String, Long>()
    private val lastSummaryHandledAtByGroup =
        mutableMapOf<String, Long>()
    private val lastSummaryBodyByGroup =
        mutableMapOf<String, String>()

    private fun boundGroupMaps() {
        while (spokenChildrenByGroup.size >
            Logic.SPOKEN_CHILD_GROUP_CAP
        ) {
            spokenChildrenByGroup.remove(
                spokenChildrenByGroup.keys.first()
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

    /** 子真念完/被停下才记，绑登记身份与子时间；
     *  同步限量落 Prefs：子念完进程被杀、汇总还挂着，
     *  重启恢复记录后汇总照样跳过，不重念第二遍。 */
    private fun recordChildSpoken(
        groupId: String,
        processedId: String,
        sbn: StatusBarNotification,
    ) {
        val record = Logic.SpokenChildRecord(
            processedId = processedId,
            childTimeMs = effectiveTime(sbn).takeIf { it > 0L }
                ?: sbn.postTime,
            spokenAtMs = System.currentTimeMillis(),
        )
        val byId = spokenChildrenByGroup.getOrPut(groupId) {
            mutableMapOf()
        }
        // 重记刷新位置，封顶先挤最久没动的。
        byId.remove(processedId)
        byId[processedId] = record
        while (byId.size > Logic.SPOKEN_CHILD_PER_GROUP_CAP) {
            byId.remove(byId.keys.first())
        }
        boundGroupMaps()
        val persisted = runCatching {
            Prefs.recordSpokenChild(
                applicationContext, groupId, record,
                record.spokenAtMs,
            )
        }.onFailure {
            Log.w(TAG, "persist spoken child failed", it)
        }.getOrDefault(false)
        if (!persisted) {
            Log.w(TAG, "persist spoken child commit failed")
        }
    }

    /** 连接时恢复持久化的子真念记录（过期/超封顶在
     *  Prefs 读时已修剪）：内存里已有的不覆盖。 */
    private fun restoreSpokenChildren() {
        val nowMs = System.currentTimeMillis()
        for ((groupId, record) in Prefs.spokenChildRecords(
            applicationContext, nowMs,
        )) {
            val byId = spokenChildrenByGroup.getOrPut(groupId) {
                mutableMapOf()
            }
            if (record.processedId !in byId) {
                byId[record.processedId] = record
            }
            while (byId.size >
                Logic.SPOKEN_CHILD_PER_GROUP_CAP
            ) {
                byId.remove(byId.keys.first())
            }
        }
        boundGroupMaps()
    }

    /** 子真念记录是否已从持久化恢复：恢复失败不置位，
     *  对账/补记前重试，汇总不因记录没恢复就重念子
     *  内容。 */
    private var spokenChildrenRestored = false

    private fun ensureSpokenChildrenRestored(): Boolean {
        if (spokenChildrenRestored) return true
        return runCatching { restoreSpokenChildren() }
            .onFailure {
                Log.w(TAG, "restore spoken children failed", it)
            }.isSuccess.also { ok ->
                if (ok) spokenChildrenRestored = true
            }
    }

    /** 抑制登记是否已从持久化恢复：失败下一轮对账
     *  重试，恢复前不种子、不放弃超龄条目。 */
    private var suppressedRestored = false

    /**
     * 恢复持久化抑制登记（catchUp/对账/种子之前）：
     *  内存已有优先，已处理/已不在活跃名单的僵尸
     *  丢弃，合并结果与落盘不一致时同步回写。返回
     *  是否恢复成功，失败调用方跳过本轮种子/对账，
     *  下一轮重试。
     */
    private fun restoreSuppressedAttempts(
        activeKeys: Set<String>?,
    ): Boolean = runCatching {
        synchronized(suppressedPersistLock) {
            val persisted = Prefs.suppressedAttempts(
                applicationContext,
            )
            val current = synchronized(suppressedAttempts) {
                suppressedAttempts.values.toList()
            }
            val merged = Logic.mergeSuppressedAttempts(
                persisted, current,
                Prefs.processedNotificationIds(applicationContext),
                // An empty active list may be a transient
                // system glitch; never let it wipe a night
                // of suppression records in one round.
                activeKeys?.takeIf { it.isNotEmpty() },
            )
            synchronized(suppressedAttempts) {
                suppressedAttempts.clear()
                merged.forEach {
                    suppressedAttempts[it.processedId] = it
                }
            }
            if (merged != persisted || merged != current) {
                persistSuppressedAttemptsLocked()
            }
        }
        suppressedRestored = true
    }.onFailure {
        Log.w(TAG, "restore suppressed attempts failed", it)
    }.isSuccess

    /** 整表同步落盘，调用方须持 suppressedPersistLock。 */
    private fun persistSuppressedAttemptsLocked() {
        val snapshot = synchronized(suppressedAttempts) {
            suppressedAttempts.values.toList()
        }
        val ok = runCatching {
            Prefs.saveSuppressedAttempts(
                applicationContext, snapshot,
            )
        }.onFailure {
            Log.w(TAG, "persist suppressed attempts failed", it)
        }.getOrDefault(false)
        if (!ok) {
            Log.w(TAG, "persist suppressed attempts commit failed")
        }
    }

    /** 删抑制登记并同步落盘（真念成/终局/划掉）：
     *  删完立刻被杀也不会重启复活。返回是否删到。 */
    private fun removeSuppressedAttempts(
        predicate: (Logic.SuppressedAttemptRecord) -> Boolean,
    ): Boolean = synchronized(suppressedPersistLock) {
        val removed = synchronized(suppressedAttempts) {
            val ids = suppressedAttempts.entries
                .filter { predicate(it.value) }.map { it.key }
            ids.forEach { suppressedAttempts.remove(it) }
            ids.isNotEmpty()
        }
        if (removed) persistSuppressedAttemptsLocked()
        removed
    }

    /** 按 key 认抑制：内容更新换指纹后旧登记仍算这条
     *  被临时拦截过，补念/种子判定与种子豁免同口径，
     *  不出现种子豁免着、补念却按超龄放弃的僵尸漏念。 */
    private fun hasSuppressionRecord(
        notificationKey: String,
    ): Boolean = synchronized(suppressedAttempts) {
        suppressedAttempts.values.any {
            it.notificationKey == notificationKey
        }
    }

    /** 汇总真处理完（念完/被停下/终局跳过）才记已处理
     *  时刻与正文：延迟判定中、等子结果、临时拦截都不
     *  提前标记，旧子宽窗判定不认没处理完的汇总。 */
    private fun markSummaryHandled(groupId: String, body: String) {
        lastSummaryHandledAtByGroup[groupId] =
            System.currentTimeMillis()
        lastSummaryBodyByGroup[groupId] = body
        boundGroupMaps()
    }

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

    /** 观察值落盘失败待重试：写失败不更新内存观察值，
     *  下一轮对账重新种子并重试写，不把新勾选误判
     *  成已观察过。 */
    private var knownSelectedWritePending = false

    /** 本实例是否已补记过进程内登记（聊天水位/短信
     *  双包）：连接时迁移失败没补成的，对账迁移成功
     *  后补一次，不等下次重连。 */
    private var primedRegisteredState = false

    /** 对账补念确定性失败次数：同一条失败 3 次登记放弃，
     *  不每分钟重试；念前失败不登记，前两次仍可补。 */
    private val reconcileFailures = mutableMapOf<String, Int>()

    /** 对账单条确定性失败记账：候选判定与补念共用
     *  同一口径，失败 3 次登记已处理放弃并清抑制，
     *  不每分钟重试、不留僵尸豁免种子；前两次仍可补。 */
    private fun noteReconcileFailure(processedId: String) {
        val fails = (reconcileFailures[processedId] ?: 0) + 1
        if (fails < 3) {
            reconcileFailures[processedId] = fails
            return
        }
        reconcileFailures.remove(processedId)
        runCatching {
            Prefs.markProcessedNotifications(
                this, listOf(processedId),
            )
        }.onFailure {
            Log.w(TAG, "reconcile give-up mark failed", it)
        }
        val key = Logic.processedIdNotificationKey(processedId)
        removeSuppressedAttempts {
            it.processedId == processedId ||
                it.notificationKey == key
        }
    }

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

    private fun <K, V> boundMap(map: MutableMap<K, V>, cap: Int) {
        synchronized(map) {
            while (map.size > cap) map.remove(map.keys.first())
        }
    }

    /**
     * 同一条短信只往岛转发一次，但去重登记真显示后才
     * 提交：先占位挡住双包第二条，岛真显示（立即/排队
     * 上岛）才记已转发；被勿扰/种子等拦下没显示
     * 就回滚占位，被 hold 住的另一包立刻重试转发——
     * 一个包静音、另一包带正文时正文那条照常弹。
     * 盐与朗读同一口径，双包跨桶靠另一包 5 秒内同
     * 内容认出；真第二条同文跨桶照常弹。
     * 返回 null 表示已被已提交/占位去重挡下不转发。
     */
    private class SmsIslandGate(
        val onShown: () -> Unit,
        val onNotShown: () -> Unit,
    )

    private fun smsIslandGate(
        title: String, body: String, salt: String,
        packageName: String, postTimeMs: Long,
        smsIdentityHash: Int?,
        eventKey: String,
        retry: () -> Unit,
        retryDeferred: () -> Unit,
    ): SmsIslandGate? {
        val saltHash = Logic.smsDedupeHash(title, body, salt)
        val contentHash = Logic.smsDedupeHash(title, body)
        val now = System.currentTimeMillis()
        var result: SmsIslandGate? = null
        val evicted = mutableListOf<SmsIslandPending>()
        // A held copy whose retry could not be registered
        // because the entry already resolved not-shown
        // retries itself after the lock (see below).
        var retrySelf = false
        var deferRetry = false
        synchronized(smsIslandPending) {
            // 身份登记已弹过：迟到双包/原样重发多久都不再
            // 弹；只念过没弹过的身份不在这里拦，照常弹
            // （朗读岛分开提交）。身份检查与占位登记同锁
            // 原子完成，锁外检查会让两份同时通过再各占位。
            if (smsIdentityHash != null && Prefs.smsIdentityHas(
                    this, smsIdentityHash,
                    Logic.SMS_IDENTITY_ISLAND,
                )
            ) {
                return null
            }
            // Expired pendings resolve as not-shown instead
            // of holding their content forever: a callback
            // that never arrived must not block the other
            // package (or a genuine later text) for good.
            val expired = smsIslandPending.values.filter {
                now - it.createdAtMs > SMS_ISLAND_PENDING_TTL_MS &&
                    !IslandController.hasPendingEvent(it.eventKey)
            }
            expired.forEach {
                smsIslandPending.remove(it.saltHash)
                evicted += it
            }
            val last = smsIslandForwardedAt[saltHash] ?: 0L
            if (now - last >= Logic.REPEAT_WINDOW_MS) {
                val committed = smsIslandForwardedFrom[contentHash]
                val pendings = smsIslandPending.values
                    .filter { it.contentHash == contentHash }
                val pending = pendings.firstOrNull {
                    // Same identity already on its way to the
                    // island blocks however long it queued;
                    // different identities are genuine second
                    // texts and never block each other.
                    (smsIdentityHash != null &&
                        it.identityHash == smsIdentityHash) ||
                        Logic.smsDualPackageRepeat(
                            it.packageName, it.postTimeMs,
                            it.identityHash,
                            packageName, postTimeMs,
                            smsIdentityHash,
                        )
                }
                val saltPending = smsIslandPending[saltHash]
                when {
                    pending != null || Logic.smsDualPackageRepeat(
                        committed?.first, committed?.second ?: 0L,
                        committed?.third,
                        packageName, postTimeMs, smsIdentityHash,
                    ) -> {
                        // Every held-back copy registers its
                        // own retry on the pending entry,
                        // salt collisions included: if that
                        // entry never shows, every held copy
                        // retries at once instead of all but
                        // the first being lost.
                        if (pending != null &&
                            !pending.entry.addRetry(retry)
                        ) {
                            // Already resolved not-shown:
                            // the retry list was handed out
                            // without this copy, registering
                            // now would swallow it. Drop the
                            // stale placeholder (the resolver
                            // removes by identity, so this is
                            // idempotent) and retry this copy
                            // itself once the lock is released.
                            // A full held list keeps the
                            // placeholder: dropping it would
                            // let every held copy pop.
                            if (pending.entry
                                    .isResolvedNotShown()
                            ) {
                                if (smsIslandPending[
                                        pending.saltHash
                                    ] === pending
                                ) {
                                    smsIslandPending.remove(
                                        pending.saltHash,
                                    )
                                }
                                retrySelf = true
                            } else {
                                // Held list full: defer this
                                // copy instead of dropping
                                // it; it re-enters the gate
                                // after the placeholder has
                                // had time to resolve.
                                deferRetry = true
                            }
                        }
                    }
                    saltPending != null -> {
                        if (!saltPending.entry.addRetry(retry)) {
                            if (saltPending.entry
                                    .isResolvedNotShown()
                            ) {
                                if (smsIslandPending[saltHash]
                                    === saltPending
                                ) {
                                    smsIslandPending
                                        .remove(saltHash)
                                }
                                retrySelf = true
                            } else {
                                // Held list full: defer this
                                // copy instead of dropping
                                // it; it re-enters the gate
                                // after the placeholder has
                                // had time to resolve.
                                deferRetry = true
                            }
                        }
                    }
                    else -> {
                        val mine = SmsIslandPending(
                            packageName, postTimeMs, saltHash,
                            smsIdentityHash,
                            contentHash = contentHash,
                            eventKey = eventKey,
                        )
                        smsIslandPending[saltHash] = mine
                        while (smsIslandPending.size > 50) {
                            // Never evict a copy still queued
                            // on the island: resolving it
                            // not-shown would let its held
                            // retry pop the same text again.
                            val oldest = smsIslandPending.values
                                .firstOrNull {
                                    it !== mine &&
                                        !IslandController
                                            .hasPendingEvent(
                                                it.eventKey,
                                            )
                                }
                                ?: break
                            smsIslandPending.remove(oldest.saltHash)
                            evicted += oldest
                        }
                        val gate = SmsIslandGate(
                            onShown = {
                                // 真显示才提交身份登记的岛
                                // 一侧；过期已被判没显示后
                                // 迟到的真显示照样登记，
                                // 不让下一份再弹一遍。
                                if (!mine.entry.resolveShown()) {
                                    return@SmsIslandGate
                                }
                                smsIdentityHash?.let { identity ->
                                    val marked = runCatching {
                                        Prefs.markSmsIdentity(
                                            applicationContext,
                                            identity,
                                            Logic.SMS_IDENTITY_ISLAND,
                                        )
                                    }.onFailure { e ->
                                        Log.w(
                                            TAG,
                                            "sms island identity " +
                                                "failed",
                                            e,
                                        )
                                    }.getOrDefault(false)
                                    if (!marked) {
                                        Log.w(
                                            TAG,
                                            "sms island identity " +
                                                "commit failed",
                                        )
                                    }
                                }
                                synchronized(smsIslandPending) {
                                    if (smsIslandPending[saltHash]
                                        === mine
                                    ) {
                                        smsIslandPending
                                            .remove(saltHash)
                                    }
                                    // Late shown after expiry:
                                    // the entry may already be
                                    // evicted, but the
                                    // forwarded registration
                                    // still lands.
                                    smsIslandForwardedAt[saltHash] =
                                        System.currentTimeMillis()
                                    smsIslandForwardedFrom[
                                        contentHash
                                    ] = Triple(
                                        packageName,
                                        postTimeMs,
                                        smsIdentityHash,
                                    )
                                    boundMap(
                                        smsIslandForwardedAt, 50,
                                    )
                                    boundMap(
                                        smsIslandForwardedFrom,
                                        50,
                                    )
                                }
                            },
                            onNotShown = {
                                val retries =
                                    mine.entry.resolveNotShown()
                                synchronized(smsIslandPending) {
                                    if (smsIslandPending[
                                            saltHash
                                        ] === mine
                                    ) {
                                        smsIslandPending
                                            .remove(saltHash)
                                    }
                                }
                                // Even when cap/expiry already
                                // evicted this entry, every
                                // held retry still runs.
                                retries.forEach { held ->
                                    runCatching { held() }
                                        .onFailure { e ->
                                            Log.w(
                                                TAG,
                                                "sms island retry " +
                                                    "failed",
                                                e,
                                            )
                                        }
                                }
                            },
                        )
                        mine.resolveNotShown = gate.onNotShown
                        result = gate
                    }
                }
            }
        }
        // Cap/expired evictions resolve outside the lock:
        // their retry re-enters this gate.
        evicted.forEach { entry ->
            runCatching { entry.resolveNotShown?.invoke() }
                .onFailure {
                    Log.w(TAG, "sms island evict failed", it)
                }
        }
        if (retrySelf) {
            runCatching { retry() }.onFailure {
                Log.w(TAG, "sms island self retry failed", it)
            }
        }
        if (deferRetry) {
            // Delayed re-entry only: this copy was never
            // held, so it must not consume retry depth.
            handler.postDelayed({
                runCatching { retryDeferred() }.onFailure {
                    Log.w(TAG, "sms island deferred retry failed", it)
                }
            }, SMS_ISLAND_RETRY_DEFER_MS)
        }
        return result
    }

    /** 提交一份登记：已处理、水位、已念行、短信去重
     *  一次落账，并清抑制登记。真念完/用户停下/终局
     *  放弃才调用，临时拦截与失败回滚不调用。 */
    private fun commitRegistration(reg: PendingRegistration) {
        val ctx = applicationContext
        runCatching {
            Prefs.markProcessedNotifications(ctx, listOf(reg.processedId))
        }.onFailure { Log.w(TAG, "processed commit failed", it) }
        reg.pendingMessagingSeen?.let {
            commitMessagingSeen(reg.notificationKey, it)
        }
        reg.pendingInboxSeen?.let {
            runCatching {
                Prefs.commitInboxSeenLines(
                    ctx, reg.notificationKey, it, reg.postTimeMs,
                )
            }.onFailure { e ->
                Log.w(TAG, "inbox seen commit failed", e)
            }
        }
        reg.smsContentHash?.let { hash ->
            synchronized(smsSpeakPending) {
                smsSpeakPending.remove(reg.processedId)
                smsSpokenFrom[hash] = Triple(
                    reg.packageName, reg.postTimeMs,
                    reg.smsIdentityHash,
                )
                boundMap(smsSpokenFrom, 50)
            }
        }
        // 真念成/终局同步删抑制并落盘：同 key 旧指纹
        // 僵尸一并删，删完被杀重启不复活。
        removeSuppressedAttempts {
            it.notificationKey == reg.notificationKey
        }
    }

    /** 临时拦截/失败抑制登记：不提交任何登记，对账
     *  重试判定；历史只留一条原地更新。登记限量落
     *  Prefs，进程被杀重启恢复，超龄仍补念。 */
    private fun suppressAttempt(
        processedId: String,
        notificationKey: String,
        reason: String,
        historyId: String,
        failureCount: Int,
        nextRetryAtMs: Long,
    ) {
        synchronized(suppressedPersistLock) {
            synchronized(suppressedAttempts) {
                // 同 key 只留最新一条：内容更新换指纹，
                // 旧登记顶掉不留僵尸；重抑制刷新位置，
                // 封顶先挤最久没动过的，不挤活跃拦截。
                val staleIds = suppressedAttempts.entries
                    .filter {
                        it.value.notificationKey == notificationKey
                    }.map { it.key }
                staleIds.forEach { suppressedAttempts.remove(it) }
                suppressedAttempts[processedId] =
                    Logic.SuppressedAttemptRecord(
                        processedId, notificationKey, reason,
                        System.currentTimeMillis(), historyId,
                        failureCount, nextRetryAtMs,
                    )
                boundMap(
                    suppressedAttempts,
                    Logic.SUPPRESSED_ATTEMPT_CAP,
                )
            }
            persistSuppressedAttemptsLocked()
        }
    }

    /** 一条排队项结束（提交或回滚）后，唤醒等它的
     *  合并汇总重新判定：子真念完汇总跳过，子被拦/
     *  失败汇总照念。汇总已不在活跃名单就不复活；
     *  活跃名单读不到就丢弃这次触发，不退回拿旧 sbn
     *  判定可能已变/已移除的内容，汇总还活跃的话
     *  下一轮对账按未登记条目重判。 */
    private fun triggerWaitingSummaries(groupId: String) {
        val waiting = synchronized(waitingSummaries) {
            val hits = waitingSummaries.values
                .filter { it.groupId == groupId }
            hits.forEach { waitingSummaries.remove(sbnKey(it.sbn)) }
            hits
        }
        for (summary in waiting) {
            handler.post {
                runCatching {
                    if (!isConnected || instance !== this) {
                        return@runCatching
                    }
                    val active = activeNotifications
                    val fresh = active?.firstOrNull {
                        sbnKey(it) == sbnKey(summary.sbn)
                    }
                    if (fresh != null) {
                        handleNotificationPosted(
                            fresh, catchUp = false,
                            summaryDelayed = true,
                        )
                    } else {
                        Log.w(
                            TAG,
                            "waiting summary dropped, active=" +
                                (active != null),
                        )
                    }
                }.onFailure {
                    Log.w(TAG, "waiting summary retry failed", it)
                }
            }
        }
    }

    /**
     * 排队项终局/失败统一收尾：摘占位，提交或回滚登记，
     * 唤醒等子结果的汇总。失败带退避抑制，临时拦截
     * 抑制等对账判定解除，终局提交不再重试。
     */
    private fun finishPending(
        reg: PendingRegistration,
        commit: Boolean,
        failureReason: String? = null,
        failed: Boolean = false,
    ) {
        synchronized(pendingRegistrations) {
            if (reg.finished) return
            reg.finished = true
            if (pendingRegistrations[reg.processedId] === reg) {
                pendingRegistrations.remove(reg.processedId)
            }
        }
        try {
            if (commit) {
                commitRegistration(reg)
            } else {
                // 回滚短信占位，另一包/对账还能念。
                if (reg.smsContentHash != null) {
                    synchronized(smsSpeakPending) {
                        smsSpeakPending.remove(reg.processedId)
                    }
                }
                val failures = reg.failureCount + if (failed) 1 else 0
                suppressAttempt(
                    reg.processedId, reg.notificationKey,
                    failureReason ?: "没念成",
                    reg.historyId, failures,
                    if (failed) {
                        System.currentTimeMillis() +
                            Logic.failureRetryDelayMs(failures)
                    } else {
                        0L
                    },
                )
            }
        } catch (e: Throwable) {
            // 落账抛错不掐断收尾：finally 照常唤醒等待
            // 中的汇总/对账 hold 住的子，不留死等。
            Log.w(TAG, "finish pending commit failed", e)
        } finally {
            runCatching {
                if (!reg.isGroupSummary) {
                    triggerWaitingSummaries(reg.groupId)
                } else {
                    // 汇总念完/失败后，被它 hold 住的子通知靠
                    // 对账立刻判定：念完的子已登记跳过，失败的
                    // 子照常补念，不等下一轮定时对账。
                    handler.post {
                        if (isConnected && instance === this) {
                            runCatching { reconcileMissed() }.onFailure {
                                Log.w(
                                    TAG,
                                    "post-summary reconcile failed", it,
                                )
                            }
                        }
                    }
                }
            }.onFailure {
                Log.w(TAG, "finish pending wake failed", it)
            }
        }
    }

    /** 汇总真念完/被停下后，判定快照内的子通知登记
     *  已处理：内容已由汇总带过，对账不把子再念一遍。
     *  只标快照内的子——念的过程中新到的子不在快照里，
     *  不登记，靠对账补念；快照里正在排队念的子不标，
     *  它的成败自己落账，失败还能重试。 */
    private fun markGroupChildrenHandled(
        snapshotChildIds: List<String>,
    ) {
        if (snapshotChildIds.isEmpty()) return
        runCatching {
            val pendingIds = synchronized(pendingRegistrations) {
                pendingRegistrations.keys.toSet()
            }
            // 带抑制记录的子没真念过、汇总正文未必带了它
            // 的新内容：不登记不清抑制，拦截解除后对账
            // 补念，不被快照吞掉。抑制按 key 认：子更新
            // 换指纹后旧登记同样挡登记，不留僵尸。
            val suppressedKeys =
                synchronized(suppressedAttempts) {
                    suppressedAttempts.values
                        .map { it.notificationKey }.toSet()
                }
            val suppressedSnapshotIds = snapshotChildIds.filter {
                Logic.processedIdNotificationKey(it) in
                    suppressedKeys
            }
            val childIds = Logic.groupChildrenToMark(
                snapshotChildIds, pendingIds,
                suppressedSnapshotIds,
            )
            if (childIds.isNotEmpty()) {
                Prefs.markProcessedNotifications(
                    applicationContext, childIds,
                )
                val markedKeys = childIds.map {
                    Logic.processedIdNotificationKey(it)
                }.toSet()
                removeSuppressedAttempts {
                    it.notificationKey in markedKeys
                }
            }
        }.onFailure {
            Log.w(TAG, "mark group children handled failed", it)
        }
    }

    /** 正在排队/念，或失败退避未到：对账不抢、不占封顶。 */
    private fun isPendingOrBackoff(
        processedId: String, notificationKey: String, nowMs: Long,
    ): Boolean = synchronized(pendingRegistrations) {
        processedId in pendingRegistrations ||
            pendingRegistrations.values.any {
                it.notificationKey == notificationKey
            }
    } || synchronized(suppressedAttempts) {
        (suppressedAttempts[processedId]?.nextRetryAtMs ?: 0L) > nowMs
    }

    /**
     * 这条能不能种子登记已处理：排队中、抑制豁免内、
     * 等子结果的汇总、延迟判定中的汇总、被同组汇总
     * hold 住的子、发布时间/补记基准在未来的，都不
     * 种子——标了已处理真结果就被吞，留给真念成提交、
     * 触发重判或时钟走过后的对账。抑制豁免不按年龄
     * 过期：带抑制记录的多久都不种子，拦截解除后
     * 对账补念。
     */
    private fun seedEligible(
        sbn: StatusBarNotification,
        nowMs: Long,
    ): Boolean {
        val key = sbnKey(sbn)
        val processedId = processedIdFor(sbn)
        val notification = sbn.notification
        val isSummary = notification != null &&
            (notification.flags and
                Notification.FLAG_GROUP_SUMMARY) != 0
        val groupId = (sbn.packageName ?: "") + "|" +
            (sbn.groupKey ?: "")
        val pending: Boolean
        val heldBySummary: Boolean
        synchronized(pendingRegistrations) {
            pending = pendingRegistrations.values.any {
                it.processedId == processedId ||
                    it.notificationKey == key
            }
            heldBySummary = !isSummary && sbn.groupKey != null &&
                pendingRegistrations.values.any {
                    it.isGroupSummary && it.groupId == groupId
                }
        }
        val suppressedExempt = synchronized(suppressedAttempts) {
            suppressedAttempts.values.any {
                it.notificationKey == key &&
                    Logic.suppressionExemptionActive(it.atMs, nowMs)
            }
        }
        val waiting = synchronized(waitingSummaries) {
            key in waitingSummaries
        }
        return Logic.seedEligible(
            postTimeMs = sbn.postTime,
            catchUpTimeMs = catchUpTime(sbn),
            nowMs = nowMs,
            pending = pending,
            suppressedExempt = suppressedExempt,
            waitingSummary = waiting,
            heldBySummary = heldBySummary,
            pendingSummary = key in pendingSummaries,
        )
    }

    /** 历史一条原地更新：同一条重试不新增历史刷屏。
     *  旧条目已被 24 小时修剪（长抑制重启恢复）时补
     *  一条新的，不让真念成的条目历史里消失。 */
    private fun writeHistory(
        entryAt: Long, appLabel: String, title: String,
        body: String, result: String, existingId: String?,
    ): String = if (existingId != null &&
        Prefs.updateHistoryResult(this, existingId, result)
    ) {
        existingId
    } else {
        Prefs.addHistory(
            this,
            Prefs.HistoryEntry(entryAt, appLabel, title, body, result),
        )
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
        // 子真念记录与抑制登记先恢复：进程被杀后汇总
        // 还挂着、勿扰拦截的条目还在，补记/对账判定
        // 时认得已念过的子与被临时拦截过的条目。恢复
        // 失败不置位，补记前与每轮对账重试。
        ensureSpokenChildrenRestored()
        restoreSuppressedAttempts(activeKeys)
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
        // 对比。观察值不提前覆盖：迁移失败/名单没拿到时
        // 新勾选种子没跑成，观察值留旧的，下一轮对账还
        // 认得出新勾选；补记对账跑完由对账更新观察值。
        val persistedKnownSelected = Prefs.knownSelectedApps(this)
        lastKnownSelected = persistedKnownSelected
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
                // 迁移没全部成功本轮连补记带种子一起跳：
                // 种子先标已处理，失败那条的旧登记被新
                // 指纹顶掉、版本门又没打，下一轮再迁也
                // 认不出它处理过。下一轮对账再迁再补。
                val migrated = runCatching {
                    migrateProcessedFingerprints(missed)
                }.onFailure {
                    Log.w(TAG, "fingerprint migration failed", it)
                }.getOrDefault(false)
                if (!migrated) {
                    Log.w(
                        TAG,
                        "fingerprint migration incomplete, " +
                            "skip catch-up and seed",
                    )
                    return@post
                }
                // catchUp 前恢复抑制登记与子真念记录：
                // 恢复失败本轮连补记带种子一起跳，下一轮
                // 对账重试——抑制没恢复就补记，超龄条目
                // 会被年龄上限放弃再被种子吞；子记录没
                // 恢复就判汇总，会把子内容重念第二遍。
                val suppressedOk = restoreSuppressedAttempts(
                    missed.map { sbnKey(it) }.toSet(),
                )
                if (!suppressedOk ||
                    !ensureSpokenChildrenRestored()
                ) {
                    Log.w(
                        TAG,
                        "restore incomplete, skip catch-up " +
                            "and seed",
                    )
                    return@post
                }
                // 进程被杀后抑制/等待/短信占位/聊天水位
                // 这些进程内登记全没了：种子之前先补记——
                // 已登记的活跃聊天/短信先把水位与双包去重
                // 补回内存，再走断开补记与一轮对账，未登记
                // 的活跃条目重新判定，临时拦截重新抑制、
                // 等子汇总重新等待、短信双包重新占位，
                // 种子只标剩下真处理完/太旧的。
                runCatching {
                    // 单条补记失败不置已补记标志：下一轮
                    // 对账重试，不把失败那条的聊天水位
                    // 永久丢掉、更新时重念旧消息。
                    val primeFailures =
                        primeRegisteredState(missed)
                    primedRegisteredState =
                        Logic.primeRegisteredGateReady(
                            primeFailures,
                        )
                    if (!primedRegisteredState) {
                        Log.w(
                            TAG,
                            "prime incomplete items=" +
                                primeFailures,
                        )
                    }
                }.onFailure {
                    Log.w(TAG, "prime registered state failed", it)
                }
                runCatching {
                    catchUpMissed(
                        missed, lastAliveBeforeConnect,
                        persistedKnownSelected,
                    )
                }.onFailure { Log.e(TAG, "catch-up failed", it) }
                val reconciled = runCatching { reconcileMissed() }
                    .onFailure {
                        Log.e(TAG, "reconnect reconcile failed", it)
                    }.getOrDefault(false)
                // 对账没跑完（名单读不到/迁移没成/单条失败）
                // 本轮不种子：临时拦截等还没重新登记的条目
                // 会被种子标已处理吞掉。下一轮对账跑完再
                // 判，旧通知靠年龄上限也不会被误补念。
                if (!reconciled) {
                    Log.w(
                        TAG,
                        "reconcile incomplete, skip seed",
                    )
                    return@post
                }
                // 补记对账跑完再把仍活跃的勾选通知登记
                // 已处理：连接前就挂着的旧通知不补念，之后
                // 对账也不把它们当漏收。登记与历史分开，
                // 删历史不重念。排队/抑制豁免/等子汇总/
                // 被汇总 hold 的子/延迟汇总/未来条目除外，
                // 种子会把它们永久吞掉。
                runCatching {
                    val selectedNow = Prefs.selectedApps(this)
                    val nowMs = System.currentTimeMillis()
                    val seedIds = missed.filter { sbn ->
                        val pkg = sbn.packageName
                        pkg != null && pkg != packageName &&
                            isSelected(pkg, selectedNow) &&
                            seedEligible(sbn, nowMs)
                    }.map { processedIdFor(it) }
                    Prefs.markProcessedNotifications(this, seedIds)
                }.onFailure { Log.w(TAG, "processed seed failed", it) }
            }
        }
    }

    /**
     * Reconnect catch-up: active notifications from ticked apps
     * that arrived while the listener was away are recorded and,
     * when the rules allow, spoken. Already-recorded or stale
     * ones are skipped, oldest ten at most, oldest first;
     * the rest are deferred to reconcile, never dropped.
     */
    /**
     * 定时/亮屏对账：活跃名单里勾选应用的通知，指纹没
     * 种子过、历史里也没有、且不太旧，判定监听漏收，
     * 走补记路径补念（历史去重防重复）。顺带给活跃
     * 来电续期勿扰记录，长通话不因一小时过期翻案。
     */
    /**
     * 重连先补记进程内登记：已登记已处理的活跃聊天
     * 通知，把当前消息列表补成聊天水位（进程被杀水位
     * 没了，下次更新不把旧消息重念）；已登记的活跃
     * 短信补双包已念记录，另一包同内容不重复念。未
     * 登记的不补——它还没真处理完，补记对账重新判定
     * 该念该抑制该等待。内存里已有登记的不覆盖。
     * 返回单条失败数：失败不吞，调用方全成功才置
     * 已补记标志，下一轮对账重试失败那条。
     */
    private fun primeRegisteredState(
        active: List<StatusBarNotification>,
    ): Int {
        val selected = Prefs.selectedApps(this)
        val registeredIds = Prefs.processedNotificationIds(this)
        var failedItems = 0
        for (sbn in active) {
            val pkg = sbn.packageName ?: continue
            if (pkg == packageName || !isSelected(pkg, selected)) {
                continue
            }
            val notification = sbn.notification ?: continue
            runCatching {
                val registered = Logic.isProcessedRegistered(
                    registeredIds, sbnKey(sbn), sbn.postTime,
                    rawFingerprint(notification),
                )
                if (!registered) return@runCatching
                val extracted = extractText(
                    notification, sbnKey(sbn), sbn.postTime,
                )
                extracted.pendingMessagingSeen?.let { seen ->
                    val hasWatermark = synchronized(messagingSeen) {
                        sbnKey(sbn) in messagingSeen
                    }
                    if (!hasWatermark) {
                        commitMessagingSeen(sbnKey(sbn), seen)
                    }
                }
                if (Logic.isSmsAliasPackage(
                        pkg, defaultSmsPackage(),
                    )
                ) {
                    val hash = Logic.smsDedupeHash(
                        extracted.title, extracted.body,
                    )
                    synchronized(smsSpeakPending) {
                        if (hash !in smsSpokenFrom) {
                            smsSpokenFrom[hash] = Triple(
                                pkg, sbn.postTime,
                                Logic.smsIdentityHash(
                                    extracted.title,
                                    extracted.body,
                                    extracted.messageTimeMs,
                                ),
                            )
                            boundMap(smsSpokenFrom, 50)
                        }
                    }
                }
            }.onFailure {
                failedItems++
                Log.w(TAG, "prime registered item failed", it)
            }
        }
        return failedItems
    }

    /** 指纹扩字段升级迁移（只跑一次，版本门在 Prefs）：
     *  活跃勾选通知同 key 同发布时间已有旧登记的，
     *  续期成新指纹登记只登记不补念。返回是否全部
     *  成功：单条算指纹失败、登记写失败都不打版本门，
     *  调用方本轮连补记带种子一起跳，下一轮再迁。
     *  活跃名单为空不烧版本门、也不算失败（没条目可
     *  误判），下一轮对账名单非空再迁。 */
    private fun migrateProcessedFingerprints(
        active: List<StatusBarNotification>,
    ): Boolean {
        if (Prefs.processedFingerprintVersion(this) >= 1) return true
        if (active.isEmpty()) return true
        val selected = Prefs.selectedApps(this)
        var failedItems = 0
        val migrateIds = Logic.fingerprintMigrationIds(
            Prefs.processedNotificationIds(this),
            active.filter { sbn ->
                val pkg = sbn.packageName
                pkg != null && pkg != packageName &&
                    isSelected(pkg, selected)
            }.mapNotNull { sbn ->
                // 逐条隔离：一条指纹算抛错只跳过它，但
                // 记失败数，整轮不打版本门。
                runCatching {
                    Triple(
                        sbnKey(sbn), sbn.postTime,
                        sbn.notification?.let { rawFingerprint(it) } ?: 0,
                    )
                }.onFailure {
                    failedItems++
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
        if (!Logic.fingerprintMigrationGateReady(failedItems)) {
            Log.w(
                TAG,
                "fingerprint migration incomplete items=" +
                    failedItems,
            )
            return false
        }
        Prefs.setProcessedFingerprintVersion(this, 1)
        return true
    }

    /** 封顶挤掉的补记条目：不登记已处理，改抑制延后，
     *  退避到期下一轮对账再判；历史只留一条原地更新。 */
    private fun suppressCappedDrop(
        sbn: StatusBarNotification,
        nowMs: Long,
        existingHistoryId: String? = null,
    ) {
        val processedId = processedIdFor(sbn)
        val existing = synchronized(suppressedAttempts) {
            suppressedAttempts[processedId]
        }
        val extracted = runCatching {
            sbn.notification?.let {
                extractText(it, sbnKey(sbn), sbn.postTime)
            }
        }.getOrNull()
        val reason = "通知太多，补记封顶" +
            Logic.CATCH_UP_MAX_ITEMS + "条，稍后重试"
        val historyId = writeHistory(
            sbn.postTime, appLabel(sbn.packageName ?: ""),
            extracted?.title.orEmpty(), extracted?.body.orEmpty(),
            "没念：$reason",
            existingHistoryId ?: existing?.historyId,
        )
        suppressAttempt(
            processedId, sbnKey(sbn), reason, historyId,
            existing?.failureCount ?: 0,
            Logic.cappedDropRetryAtMs(nowMs),
        )
    }

    /** 返回本轮是否完整跑完：名单读不到、迁移没成、
     *  新勾选种子失败、单条失败都算没跑完，连接路径
     *  据此跳过种子，不吞还没重新登记的条目。 */
    private fun reconcileMissed(): Boolean {
        // 尝试戳只管亮屏节流；成功戳只在整轮跑完且
        // 没有单条失败才打，确定性抛错/单条失败时
        // 探活能判聋走恢复，不静默全聋。
        lastReconcileAttemptAt = System.currentTimeMillis()
        if (!isConnected || instance !== this) return false
        val active = activeNotifications ?: return false
        // 连接时名单没拿到、迁移没跑成的话，对账第一
        // 轮先迁再判漏收，不批量误判刷屏。迁移没全部
        // 成功整轮跳过：新勾选种子也不跑、观察值也不
        // 更新，下一轮再迁再种，不把失败条目吞掉。
        val migrated = runCatching {
            migrateProcessedFingerprints(active.toList())
        }.onFailure {
            Log.w(TAG, "reconcile fingerprint migration failed", it)
        }.getOrDefault(false)
        if (!migrated) return false
        // 抑制登记每轮对账先恢复/对齐：连接时恢复失败
        // 的重试，落盘失败的整表重写，已处理/已划掉的
        // 僵尸清掉。恢复失败整轮跳过不种子，下一轮再
        // 试，不把被临时拦截的超龄条目放弃吞掉。子真
        // 念记录同理，恢复失败不判汇总免得重念子内容。
        if (!restoreSuppressedAttempts(
                active.map { sbnKey(it) }.toSet(),
            ) || !ensureSpokenChildrenRestored()
        ) {
            return false
        }
        // 连接时迁移首轮失败、补记没跑成的，迁移一成
        // 立刻补记水位/双包登记，不等下次重连——不补
        // 的话已登记旧聊天更新时把旧消息重念一遍。单
        // 条补记失败不置标志，下一轮继续重试。
        if (!primedRegisteredState) {
            runCatching {
                val primeFailures =
                    primeRegisteredState(active.toList())
                primedRegisteredState =
                    Logic.primeRegisteredGateReady(primeFailures)
                if (!primedRegisteredState) {
                    Log.w(
                        TAG,
                        "reconcile prime incomplete items=" +
                            primeFailures,
                    )
                }
            }.onFailure {
                Log.w(TAG, "reconcile prime failed", it)
            }
        }
        val now = System.currentTimeMillis()
        val selected = Prefs.selectedApps(this)
        // 新勾选应用：活跃旧通知只种子登记不补念。
        val known = lastKnownSelected ?: Prefs.knownSelectedApps(this)
        val newlySelected = if (known == null) {
            emptySet()
        } else {
            selected - known
        }
        // 先写种子登记成功、再落观察值：种子写抛错时
        // 观察值留旧的，下一轮仍认得出新勾选重试种子，
        // 不把旧通知当漏收补念刷屏。本轮候选判定照常
        // 排除新勾选，不抢念。
        var seedComplete = true
        if (newlySelected.isNotEmpty()) {
            runCatching {
                // 新勾选只种子旧通知：未来的不登记（时钟
                // 走过后对账还能补），排队/抑制豁免/等子
                // 汇总/被 hold 的子/延迟汇总也不登记。
                val seedIds = active.filter { sbn ->
                    val pkg = sbn.packageName
                    pkg != null && Logic.isNewlySelectedWithSmsAlias(
                        pkg, newlySelected, defaultSmsPackage(),
                    ) && seedEligible(sbn, now)
                }.map { processedIdFor(it) }
                Prefs.markProcessedNotifications(this, seedIds)
            }.onFailure {
                seedComplete = false
                Log.w(TAG, "newly selected seed failed", it)
            }
        }
        if (seedComplete) {
            // 观察值 commit 落盘成功才更新内存观察值：
            // 写失败保留旧观察值并标记待重试，下一轮
            // 仍认得出新勾选、重新种子并重试写；不吞
            // 失败把新勾选当已观察，重启后旧通知被
            // 种子吞掉不补念。无变化且无待重试不写盘。
            if (selected != lastKnownSelected ||
                knownSelectedWritePending
            ) {
                val written = runCatching {
                    Prefs.setKnownSelectedApps(this, selected)
                }.onFailure {
                    Log.w(TAG, "known selected write failed", it)
                }.getOrDefault(false)
                if (written) {
                    lastKnownSelected = selected
                    knownSelectedWritePending = false
                } else {
                    knownSelectedWritePending = true
                    seedComplete = false
                    Log.w(TAG, "known selected commit failed")
                }
            } else {
                lastKnownSelected = selected
            }
        }
        // 等子结果的汇总对账重判：子已不在队还等着是
        // 触发丢了（或活跃名单当时读不到丢弃了触发），
        // 等满宽限就拿活跃名单里的新鲜汇总重判；子真
        // 在队等满队列过期上限也重判刷新。汇总已不在
        // 活跃名单直接摘掉不复活。新勾选应用的汇总不
        // 重判念，种子口径优先。
        val rejudgedKeys = mutableSetOf<String>()
        var rejudgeFailures = 0
        runCatching {
            val stale = synchronized(waitingSummaries) {
                val hits = waitingSummaries.entries.filter { entry ->
                    val childPending =
                        synchronized(pendingRegistrations) {
                            pendingRegistrations.values.any {
                                !it.isGroupSummary &&
                                    it.groupId == entry.value.groupId
                            }
                        }
                    Logic.waitingSummaryStale(
                        entry.value.sinceMs, now, childPending,
                    )
                }
                hits.forEach { waitingSummaries.remove(it.key) }
                hits.map { it.value }
            }
            for (waiting in stale) {
                val fresh = active.firstOrNull {
                    sbnKey(it) == sbnKey(waiting.sbn)
                } ?: continue
                val pkg = fresh.packageName ?: continue
                if (!isSelected(pkg, selected) ||
                    Logic.isNewlySelectedWithSmsAlias(
                        pkg, newlySelected, defaultSmsPackage(),
                    )
                ) {
                    continue
                }
                rejudgedKeys += sbnKey(fresh)
                runCatching {
                    handleNotificationPosted(
                        fresh, catchUp = true,
                        summaryDelayed = true,
                    )
                }.onFailure {
                    rejudgeFailures++
                    Log.w(TAG, "waiting summary rejudge failed", it)
                }
            }
        }.onFailure {
            rejudgeFailures++
            Log.w(TAG, "waiting summary stale check failed", it)
        }
        var processedIds = Prefs.processedNotificationIds(this)
        val candidates = mutableListOf<StatusBarNotification>()
        // 活跃已登记通知每轮续期：长活不被 300 封顶挤出
        // 后被对账当漏收重念；续期同时清同 key 旧指纹。
        val renewIds = mutableListOf<String>()
        var candidateFailures = 0
        for (sbn in active) {
            // 逐条隔离：一条算指纹/判定抛错只记它自己，
            // 3 次登记放弃，其余候选照常判定补念，不
            // 整轮中断把后面全漏掉（与下面念候选段同
            // 口径）。
            var failureId: String? = null
            runCatching {
                val pkg = sbn.packageName ?: return@runCatching
                if (pkg == packageName) return@runCatching
                val notification = sbn.notification
                    ?: return@runCatching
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
                if (!isSelected(pkg, selected)) return@runCatching
                if (Logic.isNewlySelectedWithSmsAlias(
                        pkg, newlySelected, defaultSmsPackage(),
                    )
                ) return@runCatching
                // 本轮刚重判过的等待汇总不重复判定。
                if (sbnKey(sbn) in rejudgedKeys) return@runCatching
                // 延迟汇总等子通知中：不抢补念，进程被杀后
                // 登记里没有它，下一轮对账自然补上。等子念完
                // 结果的汇总同理，子结果触发重新判定。
                if (sbnKey(sbn) in pendingSummaries) {
                    return@runCatching
                }
                if (synchronized(waitingSummaries) {
                        sbnKey(sbn) in waitingSummaries
                    }
                ) return@runCatching
                val processedId = processedIdFor(sbn)
                failureId = processedId
                // 排队未念完/失败退避中：不抢补念、不占封顶，
                // 真念成提交登记，失败回滚后退避到期再补。
                if (isPendingOrBackoff(
                        processedId, sbnKey(sbn), now,
                    )
                ) return@runCatching
                val fingerprint = rawFingerprint(notification)
                val registered = Logic.isProcessedRegistered(
                    processedIds, sbnKey(sbn), sbn.postTime,
                    fingerprint,
                )
                if (registered) {
                    renewIds += processedId
                    return@runCatching
                }
                // 带抑制记录的是真被临时拦截过的（按 key
                // 认，内容更新换指纹也算）：豁免不按年龄
                // 过期，拦截解除后超 2 小时仍当候选补念；
                // 无记录的旧通知仍按年龄上限放弃。
                if (Logic.shouldReconcileMissed(
                        catchUpTime(sbn), now,
                        keyAlreadySeen = false,
                        alreadyRecorded = false,
                        hasSuppressionRecord =
                            hasSuppressionRecord(sbnKey(sbn)),
                    )
                ) {
                    candidates += sbn
                    processedIds = processedIds + processedId
                }
            }.onFailure {
                candidateFailures++
                Log.e(TAG, "reconcile candidate failed", it)
                noteReconcileFailure(
                    failureId ?: runCatching {
                        sbnKey(sbn) + "|" + sbn.postTime
                    }.getOrElse {
                        "pkg:" + sbn.packageName + ":" + sbn.id
                    },
                )
            }
        }
        if (renewIds.isNotEmpty()) {
            runCatching {
                Prefs.markProcessedNotifications(this, renewIds)
            }
        }
        // 封顶最旧 10 条先念：取最新会让最旧的每轮被
        // 新来的挤掉永远轮不到。挤掉的不登记已处理，
        // 改抑制延后，退避到期下一轮对账再判。
        val (capped, dropped) = Logic.catchUpCapSelection(
            candidates.sortedBy { catchUpTime(it) },
        )
        var cappedDropFailures = 0
        for (sbn in dropped) {
            runCatching { suppressCappedDrop(sbn, now) }
                .onFailure {
                    cappedDropFailures++
                    Log.w(TAG, "capped drop suppress failed", it)
                }
        }
        var itemFailures = 0
        for (sbn in capped) {
            var failureId: String? = null
            Log.w(
                TAG,
                "reconcile missed notification pkg=" + sbn.packageName,
            )
            runCatching {
                failureId = processedIdFor(sbn)
                handleNotificationPosted(sbn, catchUp = true)
            }.onFailure {
                itemFailures++
                Log.e(TAG, "reconcile item failed", it)
                noteReconcileFailure(
                    failureId ?: runCatching {
                        sbnKey(sbn) + "|" + sbn.postTime
                    }.getOrElse {
                        "pkg:" + sbn.packageName + ":" + sbn.id
                    },
                )
            }
        }
        // 部分失败不打成功戳：探活不被假成功蒙住。
        // 单条确定性失败 3 次登记放弃，之后整轮恢复
        // 打戳；期间探活判聋走重连，连接种子登记该
        // 条，不刷屏。
        val partialFailures = itemFailures + candidateFailures
        if (partialFailures == 0) {
            lastReconcileAt = System.currentTimeMillis()
        } else {
            Log.w(
                TAG,
                "reconcile partial failure items=" +
                    partialFailures,
            )
        }
        return seedComplete && partialFailures == 0 &&
            rejudgeFailures == 0 && cappedDropFailures == 0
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
        // Dedupe BEFORE the ten cap: already-recorded items
        // must not crowd unrecorded missed ones out of the cap.
        // Extraction here is a peek only (watermark commits after
        // the real decision in handleNotificationPosted, which
        // re-checks history as well). Items with a suppression
        // record were really held back by a temporary gate and
        // still catch up past the age limit; unrecorded old
        // notifications keep the original limit.
        // 逐条隔离判定：一条抛错只跳过它（对账随后
        // 还会再判），不整批补记中断。抑制按 key 认，
        // 与对账/种子豁免同口径。
        val registeredIds = Prefs.processedNotificationIds(this)
        val candidates = active.filter { sbn ->
            runCatching {
                val pkg = sbn.packageName
                pkg != null && pkg != packageName &&
                    isSelected(pkg, selected) &&
                    !Logic.isNewlySelectedWithSmsAlias(
                        pkg, newlySelected, defaultSmsPackage(),
                    ) &&
                    Logic.shouldCatchUp(
                        catchUpTime(sbn), lastAliveBeforeConnect,
                        now,
                        alreadyRecorded = false,
                        hasSuppressionRecord =
                            hasSuppressionRecord(sbnKey(sbn)),
                    ) &&
                    !Logic.isProcessedRegistered(
                        registeredIds,
                        sbnKey(sbn), sbn.postTime,
                        sbn.notification?.let {
                            rawFingerprint(it)
                        } ?: 0,
                    ) && !isPendingOrBackoff(
                        processedIdFor(sbn), sbnKey(sbn), now,
                    ) && synchronized(waitingSummaries) {
                        sbnKey(sbn) !in waitingSummaries
                    } && sbnKey(sbn) !in pendingSummaries
            }.onFailure {
                Log.w(TAG, "catch-up candidate failed", it)
            }.getOrDefault(false)
        }.sortedWith(compareBy({ it.postTime }, { sbnKey(it) }))
        // 封顶最旧 10 条先念，挤掉的延后：取最新会让
        // 最旧的每轮被挤掉永远轮不到。
        val (capped, dropped) = Logic.catchUpCapSelection(candidates)
        val droppedCount = dropped.size
        if (droppedCount > 0) {
            // 封顶挤掉的不登记已处理：改抑制延后，退避
            // 到期对账再判；历史里明说，不静默消失。
            for (sbn in dropped) {
                runCatching { suppressCappedDrop(sbn, now) }
                    .onFailure {
                        Log.w(TAG, "catch-up capped suppress failed", it)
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
         *  when really spoken (or terminal), never during
         *  extraction or mere judging/queueing. */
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
        /** 短信双包无盐内容哈希，非短信为 null；真念成
         *  才提交去重登记，判定/排队只占位。 */
        val smsContentHash: Int?,
        /** 短信身份哈希（标题+正文+消息自己的时间），
         *  无消息时间或非短信为 null；身份登记朗读与岛
         *  分开提交，迟到双包靠它认同一条。 */
        val smsIdentityHash: Int?,
        /** 重复是因为同内容正在排队/念（占位），不是已
         *  念成：第一条失败时这一条还要能重试，不终局。 */
        val repeatPending: Boolean,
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
        return IslandPrefs.dndNoPop(this) && Logic.dndBlocks(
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
        // 双包跨桶：另一包 5 秒内真念成（已提交）或正在
        // 排队念（占位）同内容，盐不同也算重复；同包真
        // 第二条不拦。判定本身不登记：这一包勿扰/
        // 没正文被拦时不占位不落账，另一包带正文照常念。
        val smsContentHash =
            if (isSmsAlias) Logic.smsDedupeHash(title, body) else null
        val smsIdentityHash = if (isSmsAlias) {
            Logic.smsIdentityHash(
                title, body, extracted.messageTimeMs,
            )
        } else {
            null
        }
        // 身份登记已念过：迟到双包/原样重发超出重复窗口
        // 仍是同一条，不重念；真第二条消息时间不同身份
        // 不同，照常念。无消息时间没有确切身份，只靠下面
        // 的短窗双包判定（同窗内真第二条同文分不开）。
        val smsIdentityRepeat = smsIdentityHash != null &&
            Prefs.smsIdentityHas(
                this, smsIdentityHash, Logic.SMS_IDENTITY_SPOKEN,
            )
        var smsDualPending = false
        val smsDualRepeat = smsContentHash != null &&
            synchronized(smsSpeakPending) {
                val committed = smsSpokenFrom[smsContentHash]
                val pendings = smsSpeakPending.values
                    .filter { it.contentHash == smsContentHash }
                smsDualPending = pendings.any {
                    // Same identity already queued/speaking
                    // blocks however long the queue held it
                    // (the 5-second window alone let a queued
                    // copy and a late copy both speak);
                    // different identities are genuine second
                    // texts and never block each other.
                    (smsIdentityHash != null &&
                        it.identityHash == smsIdentityHash) ||
                        Logic.smsDualPackageRepeat(
                            it.packageName, it.postTimeMs,
                            it.identityHash,
                            packageName, sbn.postTime,
                            smsIdentityHash,
                        )
                }
                smsDualPending || Logic.smsDualPackageRepeat(
                    committed?.first, committed?.second ?: 0L,
                    committed?.third,
                    packageName, sbn.postTime, smsIdentityHash,
                )
            }
        val activeHash = SpeakEngine.isActiveHash(hash)
        val isRepeat = !isCallNotification &&
            (smsIdentityRepeat || smsDualRepeat ||
            Logic.isRepeat(
                hash, Prefs.spokenRecords(this), now, Logic.REPEAT_WINDOW_MS
            ) || activeHash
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
        val groupId = packageName + "|" + (sbn.groupKey ?: "")
        val childFlags = if (isGroupSummary && sbn.groupKey != null) {
            summaryChildFlags(sbn, notification, GroupPurpose.SPEAK)
        } else {
            false to false
        }
        val countingChildren = if (isGroupSummary) {
            countingGroupChildren(
                sbn, notification, childFlags, GroupPurpose.SPEAK,
            )
        } else {
            emptyList()
        }
        val groupHasChildren = countingChildren.isNotEmpty()
        // 汇总只认子真念过才跳过，且真念记录绑子登记
        // 身份逐条对：算数的活跃子有没念过的（被拦/
        // 失败/更新了新内容）汇总不跳，照常念带上；
        // 子在排队/正在念则汇总等结果。子念完后已被
        // 划掉、汇总才迟到的，靠绑时间的真念记录跳过，
        // 不重复念一遍，旧汇总不被后来念的子误压。
        val groupChildSpoken = isGroupSummary &&
            (childFlags.first || childFlags.second ||
                countingChildren.isNotEmpty()) &&
            Logic.summarySkipForSpokenChildren(
                spoken = spokenChildrenByGroup[groupId]
                    ?.values ?: emptyList(),
                countingActiveChildIds = countingChildren
                    .map { processedIdFor(it) },
                summaryTimeMs = effectiveTime(sbn)
                    .takeIf { it > 0L } ?: sbn.postTime,
            )
        val groupChildPending = isGroupSummary &&
            sbn.groupKey != null &&
            synchronized(pendingRegistrations) {
                pendingRegistrations.values.any {
                    !it.isGroupSummary && it.groupId == groupId &&
                        it.notificationKey != sbnKey(sbn)
                }
            }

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
            groupChildSpoken = groupChildSpoken,
            groupChildPending = groupChildPending,
            mediaVolumeZero = mediaVolumeZero,
            doNotDisturb = doNotDisturb,
            dndNoSpeak = Prefs.dndNoSpeak(this),
            isCallNotification = isCallNotification,
            ringing = ringing,
            groupSummaryHasContent = Logic.summaryHasRealContent(body),
            silentChannelNoSpeak = Prefs.silentChannelNoSpeak(this),
            channelImportance = channelImportance,
            isSms = Logic.isSmsAliasPackage(
                packageName, defaultSmsPackage(),
            )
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
            dndBlocked = doNotDisturb && IslandPrefs.dndNoPop(this),
            dedupeSalt = dedupeSalt,
            smsContentHash = smsContentHash,
            smsIdentityHash = smsIdentityHash,
            repeatPending = smsDualPending || activeHash,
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
        isCallNotification: Boolean,
        smsIdentityHash: Int? = null,
    ): String? {
        // Queued-copy recheck: the other package may have
        // spoken this exact identity while this copy waited
        // in the queue, past every short window. Terminal
        // repeat, never a retry loop.
        // 去重关了就不拦：排队复检与到达判定同口径。
        if (Prefs.dedupe(this) &&
            smsIdentityHash != null && Prefs.smsIdentityHas(
                this, smsIdentityHash,
                Logic.SMS_IDENTITY_SPOKEN,
            )
        ) {
            return "重复的通知"
        }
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
            silentChannelNoSpeak = Prefs.silentChannelNoSpeak(this),
            channelImportance = freshImportance,
            isSms = Logic.isSmsAliasPackage(
                packageName, defaultSmsPackage(),
            )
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
     * DND), read fresh at forward time so a
     * delayed summary recheck judges the current state. A group
     * summary with children is not forwarded at all; the
     * children pop themselves.
     */
    /**
     * 岛转发，勿扰事实在转发这一刻现读：延迟转发到期时
     * 按当前状态判定，不用排队时的旧事实。静音渠道不拦
     * 岛，与朗读同口径：念也弹。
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
        onNotShown: (() -> Unit)? = null,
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
            dndBlocked = IslandPrefs.dndNoPop(this) &&
                Logic.dndBlocks(
                    currentInterruptionFilter(), canBypassDnd,
                    channelImportance, notification.category,
                    matchesInterruptionFilter = matchesFilter
                ),
            onShown = onShown,
            onNotShown = onNotShown,
        )
    }

    /**
     * 岛转发统一入口：短信双包先占位、真显示提交去重、
     * 没显示回滚并放行另一包重试；非短信直接转发。
     * 子通知真弹过才记 popped，汇总宽窗判定靠它。
     */
    private fun forwardIslandSmsAware(
        sbn: StatusBarNotification,
        notification: Notification,
        title: String,
        body: String,
        appLabel: String,
        willSpeak: Boolean,
        groupHasChildren: Boolean,
        packageName: String,
        smsSalt: String,
        smsIdentityHash: Int? = null,
        retry: SmsIslandRetry,
    ) {
        if (!Logic.isSmsAliasPackage(packageName, defaultSmsPackage())) {
            forwardIslandWithFreshFacts(
                sbn, notification, title, body, appLabel,
                willSpeak, groupHasChildren,
                onShown = { recordChildPopped(sbn) },
            )
            return
        }
        val gate = smsIslandGate(
            title, body, smsSalt, packageName, sbn.postTime,
            smsIdentityHash,
            eventKey = sbn.key
                ?: "${sbn.packageName}:${sbn.id}",
            retry = retry.retry,
            retryDeferred = retry.deferred,
        ) ?: return
        try {
            forwardIslandWithFreshFacts(
                sbn, notification, title, body, appLabel,
                willSpeak, groupHasChildren,
                onShown = {
                    recordChildPopped(sbn)
                    gate.onShown()
                },
                onNotShown = gate.onNotShown,
            )
        } catch (e: Throwable) {
            // A throw after the pending entry was taken must
            // roll it back (held copy retries), never leave
            // it holding the content forever.
            Log.w(TAG, "island forward threw, rolling back", e)
            gate.onNotShown()
        }
    }

    /**
     * 双包重试前确认通知还在，并把当前活跃的那份交给
     * 调用方重新提取：名单可读且已不在就不复活已划掉
     * 的短信；同 key 已更新成新内容（指纹变了）旧重试
     * 作废，不拿过期快照弹旧文，新内容走它自己的到达
     * 处理；名单查不到照常转发旧快照。
     */
    private fun retryIfStillActive(
        sbn: StatusBarNotification,
        action: (StatusBarNotification) -> Unit,
    ) {
        if (!isConnected || instance !== this) return
        val active = runCatching { activeNotifications }.getOrNull()
        if (active == null) {
            action(sbn)
            return
        }
        val current = active.firstOrNull {
            sbnKey(it) == sbnKey(sbn)
        } ?: return
        val oldNotification = sbn.notification
        val currentNotification = current.notification
        if (oldNotification != null && currentNotification != null &&
            rawFingerprint(oldNotification) !=
            rawFingerprint(currentNotification)
        ) {
            Log.w(TAG, "sms island retry stale, content changed")
            return
        }
        action(current)
    }

    /**
     * Recursive held-copy retry: every retry re-forwards
     * with itself as the next retry, so a copy held behind
     * successive placeholders (each resolving not-shown in
     * turn) traverses them all instead of the second level
     * being an empty retry that loses the copy. Depth is
     * capped so a pathological placeholder cycle cannot
     * loop forever.
     */
    /** One held-copy retry chain: [retry] runs when the
     *  placeholder ahead resolved not-shown and consumes
     *  depth; [deferred] is the delayed re-entry when the
     *  held list was full and consumes none. Both hand the
     *  same pair to the next layer, so depth is shared
     *  across every layer instead of resetting. */
    private class SmsIslandRetry(
        val retry: () -> Unit,
        val deferred: () -> Unit,
    )

    private fun smsIslandRetry(
        sbn: StatusBarNotification,
        forward: (StatusBarNotification, SmsIslandRetry) -> Unit,
    ): SmsIslandRetry {
        val counter = SmsIslandRetryDepth(
            SMS_ISLAND_RETRY_MAX_DEPTH,
        )
        lateinit var self: SmsIslandRetry
        self = SmsIslandRetry(
            retry = {
                if (counter.tryConsume()) {
                    retryIfStillActive(sbn) { current ->
                        forward(current, self)
                    }
                } else {
                    Log.w(
                        TAG,
                        "sms island retry depth cap reached",
                    )
                }
            },
            deferred = {
                retryIfStillActive(sbn) { current ->
                    forward(current, self)
                }
            },
        )
        return self
    }

    /** Retry forward re-extracted from the current
     *  notification: title, body, salt and identity all
     *  recomputed, never the decision-time snapshot. */
    private fun forwardIslandSmsAwareFresh(
        current: StatusBarNotification,
        willSpeak: Boolean,
        groupHasChildren: Boolean,
        retry: SmsIslandRetry,
    ) {
        val notification = current.notification ?: return
        val packageName = current.packageName ?: return
        val extracted = extractText(
            notification, sbnKey(current), current.postTime,
        )
        forwardIslandSmsAware(
            current, notification,
            title = extracted.title,
            body = extracted.body,
            appLabel = appLabel(packageName),
            willSpeak = willSpeak,
            groupHasChildren = groupHasChildren,
            packageName = packageName,
            smsSalt = smsSalt(
                extracted.pendingInboxSeen, current.postTime,
                extracted.messageTimeMs,
            ),
            smsIdentityHash = Logic.smsIdentityHash(
                extracted.title, extracted.body,
                extracted.messageTimeMs,
            ),
            retry = retry,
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
        childFlags: Pair<Boolean, Boolean>? = null,
        retry: SmsIslandRetry? = null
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
        forwardIslandSmsAware(
            sbn, notification,
            title = extracted.title,
            body = extracted.body,
            appLabel = appLabel(packageName),
            willSpeak = false,
            groupHasChildren = groupHasChildren,
            packageName = packageName,
            smsSalt = smsSalt(
                extracted.pendingInboxSeen, sbn.postTime,
                extracted.messageTimeMs,
            ),
            smsIdentityHash = Logic.smsIdentityHash(
                extracted.title, extracted.body,
                extracted.messageTimeMs,
            ),
            // A retry layer hands its own pair down: the
            // depth counter is shared, never reset by a
            // fresh closure at this layer.
            retry = retry ?: smsIslandRetry(sbn) { current, next ->
                // Re-extract from the current notification,
                // never the stale snapshot.
                val currentNotification = current.notification
                if (currentNotification != null) {
                    forwardUntickedToIsland(
                        current, currentNotification,
                        packageName, childFlags,
                        retry = next,
                    )
                }
            },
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
                        forwardIslandSmsAware(
                            sbn, notification,
                            title = decision.title,
                            body = decision.body,
                            appLabel = decision.appLabel,
                            willSpeak = decision.reason == null &&
                                !decision.alreadyAnnounced &&
                                SpeakEngine.isActiveHash(decision.hash),
                            groupHasChildren = false,
                            packageName = sbn.packageName ?: "",
                            smsSalt = decision.dedupeSalt,
                            smsIdentityHash = decision.smsIdentityHash,
                            retry = smsIslandRetry(sbn) {
                                    current, retry ->
                                forwardIslandSmsAwareFresh(
                                    current,
                                    willSpeak = decision.reason ==
                                        null &&
                                        !decision.alreadyAnnounced &&
                                        SpeakEngine.isActiveHash(
                                            decision.hash,
                                        ),
                                    groupHasChildren = false,
                                    retry = retry,
                                )
                            },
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
                                            // 真转发才记汇总已处理，
                                            // 延迟等待中不提前标记。
                                            if (sbn.groupKey != null) {
                                                markSummaryHandled(
                                                    groupId,
                                                    extractText(
                                                        notification,
                                                        sbnKey(sbn),
                                                    ).body,
                                                )
                                            }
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
                        // 立即转发/子已到跳过才记汇总已处理；
                        // 进 pendingSummaries 延迟的不提前标记，
                        // 到期真转发时再记。
                        if (isGroupSummary && !catchUp &&
                            sbn.groupKey != null
                        ) {
                            markSummaryHandled(
                                groupId,
                                extractText(
                                    notification, sbnKey(sbn),
                                ).body,
                            )
                        }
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
        // 判定不落账：聊天水位、多行已念行、已处理登记、
        // 短信双包去重都等真念成（或终局放弃）才提交；
        // 临时拦截/排队失败回滚，对账重试不永久丢。
        val title = decision.title
        val body = decision.body
        val appLabel = decision.appLabel
        val isCallNotification = decision.isCallNotification
        val hash = decision.hash
        val now = System.currentTimeMillis()
        val entryAt = if (catchUp) sbn.postTime else now
        val key = sbnKey(sbn)

        // Catch-up must not record or speak what was already
        // handled: the processed registry decides, not history,
        // so clearing history never resurrects old posts and
        // no extra no-new-message entry is produced. A live SMS
        // checks the same registry: an unchanged repost of an
        // already-handled text (same post time and fingerprint)
        // arriving after the repeat window must not be read
        // again, while a genuinely new text changes the
        // fingerprint and is judged normally.
        val processedId = processedIdFor(sbn)
        val isSmsAlias = Logic.isSmsAliasPackage(
            packageName, defaultSmsPackage(),
        )
        if ((catchUp || isSmsAlias) && Logic.isProcessedRegistered(
                Prefs.processedNotificationIds(this),
                key, sbn.postTime,
                notification.let { rawFingerprint(it) },
            )
        ) {
            // 朗读已处理不等于岛弹过：实时短信身份可认且
            // 岛还没弹过时，岛照常弹这一次（身份登记岛
            // 一侧没提交才进得来，弹过 gate 会拦）；朗读
            // 不重念。无消息时间认不准身份，不靠这条补弹，
            // 免得原样更新把旧短信又弹一遍。
            val identity = decision.smsIdentityHash
            if (!catchUp && identity != null && islandOn &&
                isConnected && instance === this &&
                Logic.smsIslandRepopFresh(
                    sbn.postTime, System.currentTimeMillis(),
                ) &&
                !Prefs.smsIdentityHas(
                    this, identity, Logic.SMS_IDENTITY_ISLAND,
                )
            ) {
                runCatching {
                    forwardIslandSmsAware(
                        sbn, notification,
                        title = title,
                        body = body,
                        appLabel = appLabel,
                        willSpeak = false,
                        groupHasChildren =
                            decision.groupHasChildrenIsland,
                        packageName = packageName,
                        smsSalt = decision.dedupeSalt,
                        smsIdentityHash = identity,
                        retry = smsIslandRetry(sbn) {
                                current, retry ->
                            forwardIslandSmsAwareFresh(
                                current,
                                willSpeak = false,
                                groupHasChildren = decision
                                    .groupHasChildrenIsland,
                                retry = retry,
                            )
                        },
                    )
                }.onFailure {
                    Log.w(TAG, "island split forward failed", it)
                }
            }
            return
        }
        val suppression = synchronized(suppressedAttempts) {
            suppressedAttempts[processedId]
        }
        fun registration(historyId: String) = PendingRegistration(
            processedId = processedId,
            notificationKey = key,
            groupId = groupId,
            isGroupSummary = isGroupSummary,
            pendingMessagingSeen = decision.pendingMessagingSeen,
            pendingInboxSeen = decision.pendingInboxSeen,
            postTimeMs = sbn.postTime,
            smsContentHash = decision.smsContentHash,
            smsIdentityHash = decision.smsIdentityHash,
            packageName = packageName,
            failureCount = suppression?.failureCount ?: 0,
            historyId = historyId,
            // 汇总判定这一刻算数子的快照：念完只标这些，
            // 念时新到的子不在快照里不被吞。
            snapshotChildIds = if (
                isGroupSummary && sbn.groupKey != null
            ) {
                countingGroupChildren(
                    sbn, notification,
                    summaryChildFlags(
                        sbn, notification, GroupPurpose.SPEAK,
                    ),
                    GroupPurpose.SPEAK,
                ).map { processedIdFor(it) }
            } else {
                emptyList()
            },
        )

        // Dust 岛转发（各走各的）：同一份提取与判定，隔离失败。
        // 补记的旧通知不转发，岛重连对账已种子化。
        // 计数/空正文汇总且子通知未到：只延迟岛转发等
        // 子通知（与未勾选路径同口径），朗读照常立即走，
        // 不先弹汇总再弹子通知重复一遍。
        // Catch-up normally never forwards to the island
        // (seeded), but an SMS held back by DND and only
        // spoken on reconcile must pop too, while it is
        // still fresh and its identity never showed.
        val catchUpIdentity = decision.smsIdentityHash
        val catchUpIslandRepop = catchUp &&
            catchUpIdentity != null &&
            Logic.smsIslandRepopFresh(
                sbn.postTime, System.currentTimeMillis(),
            ) && !Prefs.smsIdentityHas(
                this, catchUpIdentity,
                Logic.SMS_IDENTITY_ISLAND,
            )
        if (!catchUp || catchUpIslandRepop) {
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
                        pendingSummaries.remove(key)?.let {
                            handler.removeCallbacks(it)
                        }
                        forwardIslandSmsAware(
                            sbn, notification,
                            title = title,
                            body = body,
                            appLabel = appLabel,
                            willSpeak = decision.reason == null &&
                                !decision.alreadyAnnounced,
                            groupHasChildren =
                                decision.groupHasChildrenIsland,
                            packageName = packageName,
                            smsSalt = decision.dedupeSalt,
                            smsIdentityHash = decision.smsIdentityHash,
                            retry = smsIslandRetry(sbn) {
                                    current, retry ->
                                forwardIslandSmsAwareFresh(
                                    current,
                                    willSpeak = decision.reason ==
                                        null &&
                                        !decision.alreadyAnnounced,
                                    groupHasChildren = decision
                                        .groupHasChildrenIsland,
                                    retry = retry,
                                )
                            },
                        )
                    }
                    forwardMediaSessions()
                }
            }.onFailure { Log.w(TAG, "island forward failed", it) }
        }

        val pruneNow = System.currentTimeMillis()
        if (pruneNow - lastPruneAt >= PRUNE_INTERVAL_MS) {
            lastPruneAt = pruneNow
            Prefs.pruneOldRecords(this)
        }

        // 同一条已在排队/念（含同 key 更新带新内容）：
        // 不重复入队、不登记、不刷历史；新内容等旧的
        // 念完提交水位后由对账补上，只念增量。
        val pendingSame = synchronized(pendingRegistrations) {
            pendingRegistrations.values.any {
                it.processedId == processedId ||
                    it.notificationKey == key
            }
        }
        if (pendingSame) return
        // 同组汇总正在念这份内容时子通知先 hold 住：
        // 汇总念完子登记跳过，汇总失败对账再念子，
        // 不汇总子各念一遍。来电播报不 hold。
        if (!isGroupSummary && !isCallNotification &&
            sbn.groupKey != null &&
            synchronized(pendingRegistrations) {
                pendingRegistrations.values.any {
                    it.isGroupSummary && it.groupId == groupId
                }
            }
        ) {
            return
        }
        // 子通知在排队/念：汇总等结果，不跳过不登记
        // 不刷历史；子真念完汇总跳过，子被拦/失败汇总
        // 照念。对账跳过等待中的汇总，子结果触发重判。
        if (decision.reason == Logic.SUMMARY_WAITING_CHILD_REASON) {
            synchronized(waitingSummaries) {
                waitingSummaries[key] = WaitingSummary(
                    sbn, groupId, System.currentTimeMillis(),
                )
                boundMap(waitingSummaries, 50)
            }
            return
        }
        // 汇总已处理时刻/正文不在判定当下提前标记：
        // 延迟判定、等子、临时拦截、排队失败都还没处理
        // 完，提前标会让旧子宽窗认错汇总。真念完/被停
        // 下/终局跳过时才记（见结果回调与终局分支）。

        if (decision.alreadyAnnounced) {
            commitRegistration(registration(suppression?.historyId ?: ""))
            return
        }

        // Stale call from the disconnect window: record, never
        // announce a call that already ended.
        if (catchUp && isCallNotification && !decision.ringing) {
            val historyId = writeHistory(
                entryAt, appLabel, title, body,
                "没念：断开期间来电，已结束", suppression?.historyId,
            )
            commitRegistration(registration(historyId))
            return
        }

        // A no-fresh-message post reaches here as "没有可念的
        // 内容"; name it plainly in history. Terminal: the
        // watermark commits with the registration below, so
        // own/old messages never resurrect on the next update.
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
        if (reason != null && !heldForCall) {
            // 占位重复（同内容正在念）按临时拦截处理：
            // 第一条失败回滚后这一条对账重试，不终局。
            val temporary = Logic.isTemporaryBlock(reason) ||
                (reason == "重复的通知" && decision.repeatPending)
            val historyId = writeHistory(
                entryAt, appLabel, title, body,
                "没念：$reason", suppression?.historyId,
            )
            if (temporary) {
                suppressAttempt(
                    processedId, key, reason, historyId,
                    suppression?.failureCount ?: 0, nextRetryAtMs = 0L,
                )
            } else {
                if (isGroupSummary && !catchUp &&
                    sbn.groupKey != null
                ) {
                    markSummaryHandled(groupId, decision.body)
                }
                commitRegistration(registration(historyId))
            }
            return
        }
        // 排队/引擎失败退避未到：不重复入队刷历史，
        // 退避到期对账再试。
        if (suppression != null && suppression.nextRetryAtMs > now) {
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
        val historyId = writeHistory(
            entryAt, appLabel, title, body,
            when {
                heldForCall -> "通话中，挂断后补念"
                catchUp -> "断开期间收到，排队中"
                else -> "排队中"
            },
            suppression?.historyId,
        )
        // 入队前先占位登记：引擎同步回调（队列满/空文）
        // 也能正确提交或回滚，不留半截登记。
        val reg = registration(historyId)
        synchronized(pendingRegistrations) {
            pendingRegistrations[processedId] = reg
            boundMap(pendingRegistrations, 100)
        }
        decision.smsContentHash?.let { smsHash ->
            synchronized(smsSpeakPending) {
                smsSpeakPending[processedId] = SmsSpeakPending(
                    packageName, sbn.postTime, processedId,
                    decision.smsIdentityHash, smsHash,
                )
                boundMap(smsSpeakPending, 50)
            }
        }
        // 抑制登记入队时不删：排队中进程被杀，持久化
        // 抑制还在，重启对账超龄仍补念；真念成/终局
        // 提交时同步删，失败回滚时刷新登记。
        if (isCallNotification) {
            synchronized(announcedCallKeys) {
                pendingCallKeys[key] = System.currentTimeMillis()
            }
        }
        val appContext = applicationContext
        try {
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
                        isCallNotification,
                        decision.smsIdentityHash,
                    )
                },
                onDropped = { droppedReason ->
                    // 排队失败回滚登记：临时拦截（勿扰/静音/
                    // 队列满/过期等）不提交水位/已念行/已处理/
                    // 双包去重，对账重试；终局（划掉/来电结束/
                    // 忽略词等）提交，不再复活。队列满/过期
                    // 带退避，不每轮对账重复入队刷屏。收尾在
                    // finally：历史写抛错也不留占位死等。
                    val temporary = Logic.isTemporaryBlock(droppedReason)
                    val queueFailure = droppedReason == "排队太多，已跳过" ||
                        droppedReason == "排队太久，已过期"
                    try {
                        if (isCallNotification) {
                            synchronized(announcedCallKeys) {
                                pendingCallKeys.remove(key)
                            }
                        }
                        Prefs.updateHistoryResult(
                            appContext, historyId, "没念：$droppedReason"
                        )
                    } finally {
                        finishPending(
                            reg, commit = !temporary,
                            failureReason = droppedReason,
                            failed = queueFailure,
                        )
                    }
                }
            ) { outcome ->
                // 收尾在 finally：记录/历史写抛错也不留占位
                // 死等，等待中的汇总照常被唤醒。提交与否先
                // 定死再做记录，抛错不翻案。
                var commit = false
                var failureReason: String? = null
                var failed = true
                try {
                    when (outcome) {
                        SpeakEngine.Outcome.DONE -> {
                            commit = true
                            failed = false
                            if (!isGroupSummary && sbn.groupKey != null) {
                                recordChildSpoken(groupId, processedId, sbn)
                            }
                            if (isCallNotification) {
                                // Only a finished announcement is
                                // remembered; a failed/stopped one
                                // may retry on repost.
                                synchronized(announcedCallKeys) {
                                    pendingCallKeys.remove(key)
                                    announcedCallKeys[key] =
                                        System.currentTimeMillis()
                                }
                            }
                            Prefs.recordSpoken(
                                appContext, hash,
                                System.currentTimeMillis(),
                            )
                            decision.smsIdentityHash?.let { identity ->
                                if (!Prefs.markSmsIdentity(
                                        appContext, identity,
                                        Logic.SMS_IDENTITY_SPOKEN,
                                    )
                                ) {
                                    Log.w(
                                        TAG,
                                        "sms spoken identity " +
                                            "commit failed",
                                    )
                                }
                            }
                            Prefs.updateHistoryResult(
                                appContext, historyId, "已朗读",
                            )
                            if (isGroupSummary) {
                                if (!catchUp && sbn.groupKey != null) {
                                    markSummaryHandled(
                                        groupId, decision.body,
                                    )
                                }
                                markGroupChildrenHandled(
                                    reg.snapshotChildIds,
                                )
                            }
                        }
                        SpeakEngine.Outcome.STOPPED -> {
                            // 用户停下算已处理：提交登记，汇总
                            // 不再跟着念一遍，子也不被对账复活。
                            commit = true
                            failed = false
                            decision.smsIdentityHash?.let { identity ->
                                if (!Prefs.markSmsIdentity(
                                        appContext, identity,
                                        Logic.SMS_IDENTITY_SPOKEN,
                                    )
                                ) {
                                    Log.w(
                                        TAG,
                                        "sms spoken identity " +
                                            "commit failed",
                                    )
                                }
                            }
                            if (!isGroupSummary && sbn.groupKey != null) {
                                recordChildSpoken(groupId, processedId, sbn)
                            }
                            if (isCallNotification) {
                                synchronized(announcedCallKeys) {
                                    pendingCallKeys.remove(key)
                                }
                            }
                            Prefs.updateHistoryResult(
                                appContext, historyId, "没念完：被停下",
                            )
                            if (isGroupSummary) {
                                if (!catchUp && sbn.groupKey != null) {
                                    markSummaryHandled(
                                        groupId, decision.body,
                                    )
                                }
                                markGroupChildrenHandled(
                                    reg.snapshotChildIds,
                                )
                            }
                        }
                        SpeakEngine.Outcome.FAILED -> {
                            val detail = SpeakEngine.lastFailureDetail
                            val result = if (detail != null) {
                                "没念成：$detail"
                            } else {
                                "没念成：语音引擎出错"
                            }
                            failureReason = result
                            if (isCallNotification) {
                                synchronized(announcedCallKeys) {
                                    pendingCallKeys.remove(key)
                                }
                            }
                            Prefs.updateHistoryResult(
                                appContext, historyId, result,
                            )
                        }
                        SpeakEngine.Outcome.FAILED_NO_CHINESE_VOICE -> {
                            val result = "没念成：手机里没有可用的中文语音"
                            failureReason = result
                            if (isCallNotification) {
                                synchronized(announcedCallKeys) {
                                    pendingCallKeys.remove(key)
                                }
                            }
                            Prefs.updateHistoryResult(
                                appContext, historyId, result,
                            )
                        }
                    }
                } finally {
                    // 真念完/被停下才提交全部登记；引擎失败
                    // 回滚登记，退避后对账重试。
                    finishPending(
                        reg, commit = commit,
                        failureReason = failureReason, failed = failed,
                    )
                }
            }
        } catch (e: Throwable) {
            // speak 同步抛错回滚全部占位：待提交登记、
            // 短信双包占位、来电占位都摘掉并抑制延后，
            // 对账还能重试，不留死占位把这条永久吞掉。
            // 引擎已同步回调收尾过的 finishPending 幂等
            // 不二次落账。
            Log.e(TAG, "speak enqueue failed", e)
            if (isCallNotification) {
                synchronized(announcedCallKeys) {
                    pendingCallKeys.remove(key)
                }
            }
            runCatching {
                Prefs.updateHistoryResult(
                    appContext, historyId,
                    "没念成：语音引擎出错",
                )
            }
            finishPending(
                reg, commit = false,
                failureReason = "没念成：语音引擎出错",
                failed = true,
            )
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
            GroupPurpose.SPEAK -> spokenChildrenByGroup[groupId]
                ?.values?.maxOfOrNull { it.spokenAtMs }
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
    ): Boolean = countingGroupChildren(
        sbn, notification, childFlags, purpose,
    ).isNotEmpty()

    /** 算数的活跃子通知列表：汇总判定、子真念记录
     *  逐条对、汇总念完登记快照都认这份名单。 */
    private fun countingGroupChildren(
        sbn: StatusBarNotification,
        notification: Notification,
        childFlags: Pair<Boolean, Boolean>? = null,
        purpose: GroupPurpose = GroupPurpose.SPEAK,
    ): List<StatusBarNotification> {
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0) {
            return emptyList()
        }
        return try {
            val (firstAfterChild, unchanged) = childFlags
                ?: summaryChildFlags(sbn, notification, purpose)
            activeNotifications?.filter { other ->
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
                    if (!groupChildCounts(
                            effective, sbn.postTime,
                            firstAfterChild, unchanged,
                        )
                    ) {
                        false
                    } else if (purpose == GroupPurpose.ISLAND) {
                        // 岛侧子被勿扰拦下没弹过，不算数压
                        // 汇总：汇总能弹就照常弹，子全被拦
                        // 不两边都丢。静音渠道不拦岛，静音
                        // 子照常弹、照常算数。
                        val (importance, bypass, matches) =
                            channelFacts(other)
                        !(IslandPrefs.dndNoPop(this) &&
                            Logic.dndBlocks(
                                currentInterruptionFilter(), bypass,
                                importance,
                                other.notification.category,
                                matchesInterruptionFilter = matches,
                            ))
                    } else {
                        true
                    }
                }
            } ?: emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "group children lookup failed", e)
            emptyList()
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

    /** SMS is read the way DustSpeak reads it: always the newest
     *  text in the notification, with no "already seen" watermark.
     *  Repeats are left to the normal dedupe, whose identity is
     *  the last message bundle's own time: dropping it degraded
     *  the salt to a 5-second post-time bucket, which swallowed
     *  a genuine second identical text inside the bucket and
     *  re-read a dual-package copy that arrived after it. */
    private fun extractSms(
        extras: android.os.Bundle,
        notificationKey: String,
    ): Extracted {
        fun text(key: String) =
            extras.getCharSequence(key)?.toString()?.trim().orEmpty()
        var title = text(Notification.EXTRA_TITLE)
        val bundles = extras
            .getParcelableArray(Notification.EXTRA_MESSAGES)
            ?.filterIsInstance<android.os.Bundle>()
            .orEmpty()
        val messages = bundles.mapNotNull { bundle ->
            val body = bundle.getCharSequence("text")
                ?.toString()?.trim().orEmpty()
            if (body.isEmpty()) {
                null
            } else {
                Logic.ChatMessage(
                    sender = bundle.getCharSequence("sender")
                        ?.toString()?.trim().orEmpty(),
                    text = body,
                    timeMs = bundle.getLong("time", 0L),
                    isSelf = false,
                )
            }
        }.sortedBy { it.timeMs }
        if (messages.size > 1) {
            // 多条新短信全念，不只念最新一条。水位与普通
            // MessagingStyle 同一套：判定后才提交，临时拦截
            // 不提交，解除后补念仍能念全。首次见只念与最新
            // 一条相近（2 分钟内）的，通知里旧历史不翻出来念，
            // 水位照常推进到最新。
            val lastSeen = synchronized(messagingSeen) {
                messagingSeen[notificationKey]
            }
            val newest = messages.maxOf { it.timeMs }
            val window = if (lastSeen == null && newest > 0L) {
                messages.filter {
                    it.timeMs >= newest - SMS_FIRST_SIGHT_WINDOW_MS
                }
            } else {
                messages
            }
            val composed = Logic.composeMessaging(
                conversationTitle = title,
                isGroup = false,
                messages = window,
                lastSeen = lastSeen,
                nowMs = System.currentTimeMillis(),
            )
            if (composed.hasFresh && composed.body.isNotEmpty()) {
                return Extracted(
                    title = composed.title.ifEmpty { title },
                    body = composed.body,
                    messageTimeMs = composed.seen.timeMs,
                    pendingMessagingSeen = composed.seen,
                    hasFresh = true,
                )
            }
            if (lastSeen != null) {
                // 全是已处理过的：无新内容，不回退单条复活旧短信。
                return Extracted(
                    title = composed.title.ifEmpty { title },
                    body = "",
                    messageTimeMs = composed.seen.timeMs,
                    pendingMessagingSeen = composed.seen,
                    hasFresh = false,
                )
            }
        }
        var body = ""
        var messageTimeMs = 0L
        // 正文、发送人、时间取同一条消息：按时间取最新
        // 一条，不拿最后一条的时间配另一条的正文。
        val last = bundles.maxByOrNull { it.getLong("time", 0L) }
        if (last != null) {
            val sender = last.getCharSequence("sender")?.toString()?.trim().orEmpty()
            if (sender.isNotEmpty()) title = sender
            body = last.getCharSequence("text")?.toString()?.trim().orEmpty()
            if (body.isNotEmpty()) {
                messageTimeMs = last.getLong("time", 0L)
            }
        }
        if (body.isEmpty()) body = text(Notification.EXTRA_BIG_TEXT)
        if (body.isEmpty()) body = text(Notification.EXTRA_TEXT)
        if (body.isEmpty()) {
            body = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.lastOrNull()?.toString()?.trim().orEmpty()
        }
        return Extracted(title, body, messageTimeMs)
    }

    private fun extractText(
        notification: Notification,
        notificationKey: String,
        postTimeMs: Long = 0L
    ): Extracted {
        val extras = notification.extras ?: return Extracted("", "")
        val isSms = notificationKey.split('|').any {
            Logic.isSmsAliasPackage(it, defaultSmsPackage())
        }
        if (isSms) return extractSms(extras, notificationKey)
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
                synchronized(waitingSummaries) {
                    waitingSummaries.remove(key)
                }
                // 临时拦截等重试的条目被划掉：登记已处理
                // 并清抑制，对账不复活用户已划掉的通知。
                // 排队中的条目由 dropForNotification 回调
                // 终局提交，这里只清抑制登记本身。
                runCatching {
                    val hadSuppression = removeSuppressedAttempts {
                        it.notificationKey == key
                    }
                    if (hadSuppression) {
                        Prefs.markProcessedNotifications(
                            this, listOf(processedIdFor(sbn)),
                        )
                    }
                }.onFailure {
                    Log.w(TAG, "removal suppression clear failed", it)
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
        // 首次见多条短信只念最新 2 分钟内的，旧历史不翻念。
        private const val SMS_FIRST_SIGHT_WINDOW_MS = 120_000L
        private const val SUMMARY_DELAY_MS = 2_500L
        private const val SMS_ISLAND_PENDING_TTL_MS =
            10L * 60 * 1000
        private const val SMS_ISLAND_RETRY_DEFER_MS = 5_000L
        private const val SMS_ISLAND_RETRY_MAX_DEPTH = 20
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

        // 待提交/抑制/双包登记放 companion：引擎队列与
        // 朗读结果回调跨服务实例存活，实例重建后新判定
        // 仍认得出占位，不重复入队、不重复念双包。
        private val pendingRegistrations:
            MutableMap<String, PendingRegistration> =
            java.util.Collections.synchronizedMap(
                java.util.LinkedHashMap()
            )
        private val suppressedAttempts:
            MutableMap<String, Logic.SuppressedAttemptRecord> =
            java.util.Collections.synchronizedMap(
                java.util.LinkedHashMap()
            )
        /** 抑制登记增删与整表落盘互斥：恢复合并、真念
         *  删除、新增抑制都持这把锁落盘，旧快照不覆盖
         *  新登记，删除不被恢复复活。 */
        private val suppressedPersistLock = Any()
        private val waitingSummaries:
            MutableMap<String, WaitingSummary> =
            java.util.Collections.synchronizedMap(
                java.util.LinkedHashMap()
            )
        private val smsSpeakPending:
            MutableMap<String, SmsSpeakPending> =
            java.util.Collections.synchronizedMap(
                java.util.LinkedHashMap()
            )
        private val smsIslandPending:
            MutableMap<Int, SmsIslandPending> =
            java.util.Collections.synchronizedMap(
                java.util.LinkedHashMap()
            )

        /** 短信双包已提交去重（真念成 / 真显示后才记）：
         *  无盐内容哈希 -> (包名, 发布时间)，跨桶认同一条。 */
        private val smsSpokenFrom:
            MutableMap<Int, Triple<String, Long, Int?>> =
            java.util.Collections.synchronizedMap(
                java.util.LinkedHashMap()
            )
        private val smsIslandForwardedFrom:
            MutableMap<Int, Triple<String, Long, Int?>> =
            java.util.Collections.synchronizedMap(
                java.util.LinkedHashMap()
            )
        private val smsIslandForwardedAt: MutableMap<Int, Long> =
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
