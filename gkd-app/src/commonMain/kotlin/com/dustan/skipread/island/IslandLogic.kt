package com.dustan.skipread.island

import kotlin.math.abs
import kotlin.math.min

/**
 * Dust 岛纯逻辑：过滤、优先级、排队。无 Android 依赖，可单测。
 * 与通知朗读各走各的：岛看通知栏真有新消息，朗读看勾选，
 * willSpeak 只是交叉标记（显示声波还是静音），不决定弹不弹。
 */
object IslandLogic {

    enum class Kind { CALL, NOTIFICATION, MUSIC, CHARGING }

    /**
     * 岛窗口真状态（岛页/首页显示用，不拿开关与权限推测冒充）：
     * UNKNOWN 还没建过窗（或失败已清、待重新判定）；
     * ORDINARY 普通悬浮窗显示中；A11Y 无障碍层显示中
     * （能盖横幅）；FALLBACK_ORDINARY 无障碍层建窗失败
     * 已退普通层（能显示、盖不住横幅）；
     * FAILED_NO_PERMISSION 建窗失败、岛显示不了——无障碍
     * 层失败且没普通悬浮窗权限，或普通窗 addView 失败，
     * 两者都置此态，不留 UNKNOWN 假报可用。
     */
    enum class WindowStatus {
        UNKNOWN, ORDINARY, A11Y, FALLBACK_ORDINARY, FAILED_NO_PERMISSION
    }

    /**
     * 窗口可用口径（首页计数/状态行与岛页共用一份）：
     * 普通悬浮窗授权，或无障碍层开关开且无障碍在跑；
     * 建窗失败态一票否决（普通窗都 addView 失败时有
     * 授权也显示不了）。UNKNOWN 是还没建过窗/失败已清
     * 待重新判定，有权限就算可用——下次真建窗失败会
     * 置失败态，不会一直假开启。
     */
    fun windowUsable(
        overlayGranted: Boolean,
        a11yOverlay: Boolean,
        a11yRunning: Boolean,
        status: WindowStatus,
    ): Boolean =
        status != WindowStatus.FAILED_NO_PERMISSION &&
            (overlayGranted || (a11yOverlay && a11yRunning))

    /** 试弹结果：被挡时说明原因，不给一句笼统失败。 */
    enum class PreviewResult {
        OK, NO_PERMISSION, SUPPRESSED, BLOCKED_BY_CONTENT, ALREADY_PREVIEWING
    }

    data class Event(
        val key: String,
        val packageName: String,
        val appLabel: String,
        val title: String,
        val body: String,
        val willSpeak: Boolean,
        val kind: Kind = Kind.NOTIFICATION,
        val at: Long = 0L,
        val groupKey: String? = null,
        val isGroupSummary: Boolean = false,
    )

    /** offer 结果：立即显示 / 排队等候 / 内容没变或被抑制 / 被丢弃（已见去重、队列满）。 */
    enum class OfferResult { IMMEDIATE, QUEUED, UNCHANGED, DROPPED }

    /** removeByKey 结果：删的是当前条（下一条顶上）/ 排队条（只刷新小泡）/ 没找到。 */
    enum class RemoveResult { CURRENT, QUEUED, NONE }

    /** 普通条显示时长；来电靠通知移除/挂断收，另有硬上限兜底。 */
    const val SHOW_MS = 4500L

    /**
     * 当前条最长寿命硬上限（卡死自恢复兜底）：普通条从露面起
     * 最多 15 秒（续命封顶 13.5 秒以内，超了说明计时已丢/被
     * 睡眠暂停，强制收）；来电自最后一次更新/活跃对账确认起
     * 最多 10 分钟（长通话靠通话计时更新与活跃名单对账续命，
     * 不中途消失；名单查不到且更新停了也不永驻，收后同 key
     * 更新走手动抑制不重弹）。
     */
    const val NORMAL_MAX_CURRENT_MS = 15_000L
    const val CALL_MAX_CURRENT_MS = 600_000L

    /** 来电绝对上限：从第一次露面算，内容一直变也不无限续命。 */
    const val CALL_ABSOLUTE_MAX_MS = 4L * 60 * 60 * 1000

    fun maxCurrentMs(kind: Kind): Long = when (kind) {
        Kind.CALL -> CALL_MAX_CURRENT_MS
        else -> NORMAL_MAX_CURRENT_MS
    }

    /**
     * 排队上限（不含当前条）：普通条进满队丢最旧普通条；
     * 来电抢占满队时被抢当前条回队保住，淘汰最旧排队条
     * （非回队条）；队列全是来电时新来电丢最旧来电。
     */
    const val MAX_QUEUE = 5

    /** 普通条排队超过这个时长还没轮到就丢，不弹旧消息；来电豁免。 */
    const val QUEUE_TTL_MS = 30_000L

    /**
     * 同 key 同内容消失/被收起后短时间内 repost 不重复弹；
     * 内容变了放行。活跃种子化的已见不过期，靠移除/对账清。
     */
    const val SEEN_TTL_MS = 60_000L

    /**
     * 手动收起来电的抑制时长：每次同 key 来电更新都续期（滑动），
     * 通话中不重弹；移除事件漏了时，更新停了满这个时长自动解除，
     * 不挡下一通同 key 来电。挂断移除仍立即清。
     */
    const val CALL_SUPPRESS_TTL_MS = 300_000L

    /** 同 key 高频更新续命上限：重置计时次数与总显示时长双封顶，防饿死排队条。 */
    const val MAX_RENEWALS = 3
    const val MAX_CURRENT_MS = SHOW_MS * 3

    /** 优先级：来电 > 新通知 > 音乐常驻 > 充电常驻。数值大者优先。 */
    fun priority(kind: Kind): Int = when (kind) {
        Kind.CALL -> 4
        Kind.NOTIFICATION -> 3
        Kind.MUSIC -> 2
        Kind.CHARGING -> 1
    }

    /**
     * 条目实际排队优先级：充电弹一下虽走当前条队列，级别
     * 必须最低——排在一切真实通知/来电之后，后到的真实
     * 通知也能插到它前面，不越级占屏、挤队。
     */
    fun eventPriority(event: Event): Int =
        if (event.key == "charging-transient") 0 else priority(event.kind)

    /** 短信系统组件包名：与默认短信应用双发同一条短信。 */
    const val SMS_SERVICE_PACKAGE = "com.android.mms.service"

    /** 双包短信去重窗：两包先后到岛的间隔在此内算同一条。 */
    const val SMS_DUAL_PACKAGE_WINDOW_MS = 30_000L

    /**
     * 双包短信同一条判定：不同 key、不同包、其中一个是
     * 系统短信组件，正文相同且标题相同（或一边空白），
     * 到达时刻相差在去重窗内。同包同文是真第二条，不拦；
     * 两个普通应用同文也不拦，只认短信双包这一对。
     */
    fun isSmsDualPackageDuplicate(event: Event, other: Event): Boolean {
        if (event.kind != Kind.NOTIFICATION ||
            other.kind != Kind.NOTIFICATION
        ) return false
        if (event.key == other.key ||
            event.packageName == other.packageName
        ) return false
        if (event.packageName != SMS_SERVICE_PACKAGE &&
            other.packageName != SMS_SERVICE_PACKAGE
        ) return false
        if (event.body.isBlank() || event.body != other.body) return false
        if (event.title.isNotBlank() && other.title.isNotBlank() &&
            event.title != other.title
        ) return false
        if (event.at <= 0L || other.at <= 0L) return true
        return abs(event.at - other.at) <= SMS_DUAL_PACKAGE_WINDOW_MS
    }

    /** 岛右侧状态图标：充电电池 / 静音 / 不显示。画出来，不用 emoji。 */
    enum class StatusIcon { BATTERY, MUTE, NONE }

    fun statusIcon(
        chargingEvent: Boolean,
        kind: Kind,
        willSpeak: Boolean,
    ): StatusIcon = when {
        chargingEvent -> StatusIcon.BATTERY
        // 不再挂静音图标：没勾应用、音量 0、暂停、勿扰、
        // 夜里都会让 willSpeak 为假，挂红叉全是误导。
        else -> StatusIcon.NONE
    }

    /**
     * 子通知「真弹过」登记时机：只有它正当当前条、预览
     * 没占屏、窗口真可见且未被抑制时才登记。排队中、
     * 锁屏/横屏/全屏藏着、建窗失败时都不算真弹，
     * 登记推迟到真露面那一刻，不提前压迟到汇总。
     */
    /**
     * Shown/not-shown outcome counts per event key. A caller
     * holding a dedupe placeholder asks [has] before expiring
     * it: expiring while the event is still queued on the
     * island would release a held duplicate to pop the same
     * notification a second time. An orphaned count (its
     * callback was lost without ever reporting) must not
     * block that expiry forever, so removal points prune
     * entries that are no longer current/queued/callbacked
     * once they are older than a grace window (an in-flight
     * forward whose post has not run yet is younger than
     * that and is never pruned). The map is also capped:
     * acquiring past the cap evicts the oldest entry.
     */
    class PendingOutcomeTracker(
        private val cap: Int = 500,
    ) {
        private class Entry(
            // (token, acquire time) per outstanding acquire.
            val acquires: MutableList<Pair<Long, Long>>,
        ) {
            val count: Int get() = acquires.size
            val firstAtMs: Long get() = acquires.first().second
        }

        private val lock = Any()
        private val entries = mutableMapOf<String, Entry>()
        private var nextToken = 0L

        /** Registers one outstanding outcome and returns
         *  its token: [release] only ever deducts the
         *  acquire the token came from. */
        fun acquire(key: String, nowMs: Long): Long =
            synchronized(lock) {
                val token = ++nextToken
                val existing = entries[key]
                if (existing != null) {
                    // Queue every acquire: orphan pruning
                    // must only drop the aged acquires, never
                    // a live count acquired again recently
                    // under an old first-acquire timestamp.
                    existing.acquires += token to nowMs
                    return@synchronized token
                }
                while (entries.size >= cap && entries.isNotEmpty()) {
                    val oldest = entries.entries
                        .minByOrNull { it.value.firstAtMs }
                        ?.key ?: break
                    entries.remove(oldest)
                }
                entries[key] = Entry(
                    mutableListOf(token to nowMs),
                )
                token
            }

        /** Deducts exactly the acquire [token] came from.
         *  A late callback whose acquire was already
         *  pruned, evicted or released deducts nothing —
         *  it can never eat a newer acquire's count. */
        fun release(key: String, token: Long) {
            synchronized(lock) {
                val existing = entries[key]
                    ?: return@synchronized
                existing.acquires.removeAll { it.first == token }
                if (existing.acquires.isEmpty()) {
                    entries.remove(key)
                }
            }
        }

        fun has(key: String): Boolean = synchronized(lock) {
            (entries[key]?.count ?: 0) > 0
        }

        /**
         * Drops orphaned counts: keys outside [keep] whose
         * first acquire is older than [graceMs]. Returns the
         * pruned keys. Kept keys (current, queued, or with a
         * stored callback) are never pruned however old:
         * a long lock-screen queue is not an orphan.
         */
        fun pruneOrphans(
            keep: Set<String>,
            nowMs: Long,
            graceMs: Long,
        ): List<String> = synchronized(lock) {
            val orphans = mutableListOf<String>()
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val (key, entry) = iterator.next()
                if (key in keep) continue
                // Drop only the aged acquires in the queue;
                // a recent re-acquire under the same key is
                // live and must survive orphan cleanup.
                entry.acquires.removeAll {
                    nowMs - it.second > graceMs
                }
                if (entry.acquires.isEmpty()) {
                    iterator.remove()
                    orphans += key
                }
            }
            orphans
        }
    }

    fun shouldFireShownCallback(
        isCurrent: Boolean,
        previewShowing: Boolean,
        rootVisible: Boolean,
        attachedOrPending: Boolean,
        suppressed: Boolean,
    ): Boolean = isCurrent && !previewShowing && rootVisible &&
        attachedOrPending && !suppressed

    /** 形象动画开关提示：没选形象/岛关着时开关拨了也没反应，要明说。 */
    enum class MascotAnimationHint { NONE, NEED_MASCOT, NEED_ISLAND }

    fun mascotAnimationHint(
        mascot: Int,
        islandEnabled: Boolean,
    ): MascotAnimationHint = when {
        clampMascot(mascot) == MASCOT_OFF ->
            MascotAnimationHint.NEED_MASCOT
        !islandEnabled -> MascotAnimationHint.NEED_ISLAND
        else -> MascotAnimationHint.NONE
    }

    /**
     * 只弹新提醒：常驻通知（音乐播放条、下载进度、保活）、
     * 进度类、自己的通知、无内容，都不弹。
     * 音乐常驻走 MediaSession，不走通知。
     * 分组汇总有子通知时不弹（子通知自己弹，汇总只会重复）；
     * 无子通知时汇总就是唯一载体，照常弹，其他过滤照常。
     * 静音渠道照常弹，与朗读同口径（念也弹）：静音短信
     * 念出来却不弹岛，两边口径必须一致。
     * 勿扰以调用方算好的 dndBlocked 为准（放行/绕过/全拦
     * 已在判定里含全），被拦不弹、放行的来电照常弹。
     * 来电豁免 ongoing：很多拨号器响铃即 ongoing，不豁免就来电不弹；
     * 同 key 去重在 State 里防通话计时更新重弹。
     */
    fun shouldShow(
        isOngoing: Boolean,
        isGroupSummary: Boolean,
        hasProgress: Boolean,
        category: String?,
        isOwnPackage: Boolean,
        hasContent: Boolean,
        groupHasChildren: Boolean = false,
        dndBlocked: Boolean = false,
    ): Boolean {
        if (isOwnPackage) return false
        if (isGroupSummary && groupHasChildren) return false
        if (!hasContent) return false
        if (dndBlocked) return false
        if (isOngoing && category != "call") return false
        if (hasProgress) return false
        if (category == "transport" || category == "progress" ||
            category == "service" || category == "status"
        ) return false
        return true
    }

    /**
     * 系统「正在其他应用的上层显示」提醒不是用户消息，岛绝不弹它。
     * 这条通知来自 android/systemui，标题或正文带上层显示字样。
     */
    fun isSystemOverlayReminder(
        packageName: String,
        title: String,
        body: String,
    ): Boolean {
        if (packageName != "android" && packageName != "com.android.systemui") {
            return false
        }
        val text = title + body
        return text.contains("上层显示") ||
            text.contains("displaying over", ignoreCase = true) ||
            text.contains("shown on top", ignoreCase = true)
    }

    /** 岛大小倍率：大/超大按比例放大宽高字号。 */
    fun sizeScale(level: Int): Float = when (level) {
        1 -> 1.18f
        2 -> 1.38f
        else -> 1f
    }

    /** 排队小泡独立占位宽（dp），随大小档位缩放。 */
    fun bubbleExtraDp(level: Int, hasBubble: Boolean): Int =
        if (hasBubble) (36 * sizeScale(level)).toInt() else 0

    /**
     * 展开宽（dp）：随大小档位放大，窄屏按档位收窄边距钳制，
     * 有小泡时先扣掉小泡位，岛+小泡+边距不超屏宽。
     */
    /** 左右加宽微调范围（dp）：点加号两边放长、减号两边放窄，与大小档位并存。 */
    fun clampWidthAdjust(adjustDp: Int): Int = adjustDp.coerceIn(-80, 80)

    /**
     * 宽度钳制：上限 = 屏宽 - 边距 - 小泡位，下限取
     * min(下限, 上限)，极窄屏下限不覆盖上限，
     * 岛先缩到 0 也不裁小泡（屏宽够放小泡时岛+小泡不超屏）。
     */
    private fun clampedWidthDp(
        desired: Int,
        screenWidthDp: Int,
        margin: Int,
        bubbleDp: Int,
        floorDp: Int,
    ): Int {
        val cap = (screenWidthDp - margin - bubbleDp).coerceAtLeast(0)
        return min(desired, cap).coerceAtLeast(min(floorDp, cap))
    }

    fun expandedWidthDp(
        screenWidthDp: Int,
        level: Int,
        hasBubble: Boolean,
        widthAdjustDp: Int = 0,
    ): Int {
        val desired = (340 * sizeScale(level)).toInt() + clampWidthAdjust(widthAdjustDp)
        val margin = when (level) {
            1 -> 16
            2 -> 8
            else -> 24
        }
        return clampedWidthDp(
            desired, screenWidthDp, margin, bubbleExtraDp(level, hasBubble), 160,
        )
    }

    /** 常住（听歌/充电，含充电弹一下）宽（dp），口径与展开一致。 */
    fun residentWidthDp(
        screenWidthDp: Int,
        level: Int,
        hasBubble: Boolean,
        widthAdjustDp: Int = 0,
    ): Int {
        val desired = (240 * sizeScale(level)).toInt() + clampWidthAdjust(widthAdjustDp)
        val margin = when (level) {
            1 -> 64
            2 -> 48
            else -> 80
        }
        return clampedWidthDp(
            desired, screenWidthDp, margin, bubbleExtraDp(level, hasBubble), 140,
        )
    }

    /** 展开态判定：来电/通知展开；充电弹一下与常住同宽，不展开。 */
    fun isExpanded(event: Event): Boolean =
        (event.kind == Kind.NOTIFICATION || event.kind == Kind.CALL) &&
            event.key != "charging-transient"

    enum class TouchAction { TAP, SWIPE_UP, IGNORE }

    /**
     * 岛触摸方向判定（dp）：上滑必收——距离放宽到 16dp，
     * 方向放宽到横向位移不超过上滑两倍的斜上滑也算
     * （真机上滑天然带横向漂移，旧判定要求上滑占绝对主导，
     * 加上抬手落在岛外被窗口吞掉，上滑收不掉）。
     * 轻点才算点按，横滑/下滑一律忽略，不误触停朗读。
     */
    fun touchAction(
        dxDp: Float,
        dyDp: Float,
        durationMs: Long = 0L,
    ): TouchAction = when {
        dyDp <= -16f && -dyDp * 2f >= abs(dxDp) -> TouchAction.SWIPE_UP
        // 长按不算点按：按住超过 500ms 松手不回应用、不收岛。
        durationMs > 500L -> TouchAction.IGNORE
        abs(dxDp) <= 12f && abs(dyDp) <= 12f -> TouchAction.TAP
        else -> TouchAction.IGNORE
    }

    // PlaybackState 状态值镜像（纯逻辑不引 Android 类型）。
    const val PLAYBACK_NONE = 0
    const val PLAYBACK_STOPPED = 1
    const val PLAYBACK_PAUSED = 2
    const val PLAYBACK_PLAYING = 3
    const val PLAYBACK_ERROR = 7

    /**
     * 多个媒体会话对账选正在播放的：取最近更新状态的那个，
     * 同刻取先到的。没有在播返回 -1。
     */
    fun selectPlayingIndex(states: List<Int>, updateTimes: List<Long>): Int {
        var best = -1
        for (i in states.indices) {
            if (states[i] != PLAYBACK_PLAYING) continue
            if (best < 0 ||
                updateTimes.getOrElse(i) { 0L } > updateTimes.getOrElse(best) { 0L }
            ) {
                best = i
            }
        }
        return best
    }

    /**
     * 缓冲/连接/快进快退/切歌这类过渡状态：不清手动抑制，
     * 也不复活手动收起的常驻，等真 PLAYING 或真暂停再定。
     */
    fun isTransientPlaybackState(state: Int): Boolean =
        state == 4 || state == 5 || state == 6 || state == 8 ||
            state == 9 || state == 10 || state == 11

    /** 真暂停/停止/出错/无状态：音乐常驻收起，手动抑制一并清。 */
    fun isEndedPlaybackState(state: Int): Boolean =
        state == PLAYBACK_NONE || state == PLAYBACK_STOPPED ||
            state == PLAYBACK_PAUSED || state == PLAYBACK_ERROR

    /**
     * 音乐缓冲等过渡状态最长保留常驻时长：缓冲/连接超过
     * 这个时长还没真播放，常驻收起不永驻（回调保留，
     * 真播放回来重新上岛；手动抑制不清除）。
     */
    const val MUSIC_TRANSIENT_TIMEOUT_MS = 30_000L

    fun musicTransientExpired(since: Long, now: Long): Boolean =
        since > 0L && now - since >= MUSIC_TRANSIENT_TIMEOUT_MS

    /** 位置微调写入与迁移返回共用同一范围，旧存储超范围也夹回来。 */
    fun clampOffsetX(xDp: Int): Int = xDp.coerceIn(-60, 60)
    fun clampOffsetY(yDp: Int): Int = yDp.coerceIn(-44, 80)

    /**
     * 同歌元数据补全判定：同应用，歌名/歌手每项要么旧值
     * 空白（迟到补上）、要么与新值相同。空白→填上算同一首
     * 歌补全，不算切歌：手动收起的常驻不复活、闲置形象的
     * 上滑收起标记不清除。非空→不同非空（任一项）或换
     * 应用才是真切歌。完全相同也算补全（同歌刷新）。
     */
    fun isMusicMetadataCompletion(old: Event, new: Event): Boolean {
        if (old.kind != Kind.MUSIC || new.kind != Kind.MUSIC) return false
        if (old.packageName != new.packageName) return false
        fun fieldCompleted(oldValue: String, newValue: String): Boolean =
            oldValue.isBlank() || oldValue == newValue
        return fieldCompleted(old.title, new.title) &&
            fieldCompleted(old.body, new.body)
    }

    /** 声波该不该跑：说话/听歌中、非省电、系统动画开着，三者齐。 */
    fun shouldStartWave(
        speaking: Boolean,
        powerSave: Boolean,
        animatorsEnabled: Boolean,
    ): Boolean = speaking && !powerSave && animatorsEnabled

    /**
     * 声波动画只认真在出声：willSpeak 是转发时的预测
     * （排队等念/复查被拦都可能没声），预测成立但引擎
     * 还没真念时声波只静态显示不跳；听歌与试弹照常跳。
     */
    fun waveAnimationAllowed(
        willSpeak: Boolean,
        isMusic: Boolean,
        isPreview: Boolean,
        actuallySpeaking: Boolean,
    ): Boolean = isMusic || isPreview || (willSpeak && actuallySpeaking)

    /**
     * 常驻形象动画该不该跑：只看动画开关与省电。
     * 手动帧按时钟算相位，不受系统动画时长比例影响，
     * 系统动画关着也必须动；声波/弹出仍跟系统（见
     * shouldStartWave 与宽度动画门控）。
     */
    fun shouldStartMascotAnimation(
        animationEnabled: Boolean,
        powerSave: Boolean,
    ): Boolean = animationEnabled && !powerSave

    /** 手动帧间隔（ms）：约 15fps，呼吸浮动够顺，省电。 */
    const val MASCOT_FRAME_INTERVAL_MS = 66L

    /** 暂停超过这个时长，恢复时丢弃排队旧通知（来电除外）。 */
    const val LONG_PAUSE_DROP_MS = 120_000L

    /**
     * 帧循环兜底实查间隔（帧数）：每帧只看本地标志，
     * 系统实查（悬浮窗权限/省电/锁屏/熄屏/横屏/偏好）
     * 降到约 1 秒一次（15 帧乘 66ms），不每帧 binder 查询。
     */
    const val MASCOT_FALLBACK_EVERY_FRAMES = 15

    /** 第 frameCount 帧是否到兜底实查点（从 1 数）。 */
    fun mascotFallbackDue(frameCount: Int): Boolean =
        frameCount > 0 && frameCount % MASCOT_FALLBACK_EVERY_FRAMES == 0

    /**
     * 每帧本地停帧判定：只看本地状态（代次、开关缓存、
     * 抑制标志、窗口附着与可见、闲置显示），不做任何
     * 系统服务查询。返回第一个成立的停帧原因，全不成立
     * 返回 null。熄屏/锁屏/省电/横屏/全屏/关岛/关开关
     * 靠广播与回调即时停帧并更新本地标志，漏掉的由
     * 约 1 秒一次的兜底实查补停。
     */
    fun mascotLocalBlockReason(
        generationCurrent: Boolean,
        animationEnabledCache: Boolean,
        suppressedCache: Boolean,
        attached: Boolean,
        visible: Boolean,
        idleShowing: Boolean,
    ): String? = when {
        !generationCurrent -> "stale-generation"
        !animationEnabledCache -> "switch-off"
        suppressedCache -> "suppressed"
        !attached -> "window-not-attached"
        !visible -> "mascot-not-visible"
        !idleShowing -> "not-idle"
        else -> null
    }

    /** 形象动画单程周期（ms）：0 到峰值，往返一个整周期翻倍。 */
    const val MASCOT_ANIMATION_PERIOD_MS = 1400L

    /** A 呼吸浮动幅度：上下 2.5dp、缩放 1.5%，无倾斜无左右。 */
    const val MASCOT_LIFT_DP = 2.5f
    const val MASCOT_SCALE_AMPLITUDE = 0.015f

    /**
     * 手动帧相位：按已流逝时间算 0..1 往返相位（先加速
     * 后减速，与旧系统动画同曲线同幅度）。负时间按 0，
     * 整周期回到起点，半周期到峰值。
     */
    fun mascotFramePhase(elapsedMs: Long): Float {
        val cycle = MASCOT_ANIMATION_PERIOD_MS * 2
        val t = ((elapsedMs % cycle) + cycle) % cycle
        val x = if (t <= MASCOT_ANIMATION_PERIOD_MS) {
            t.toFloat() / MASCOT_ANIMATION_PERIOD_MS
        } else {
            (cycle - t).toFloat() / MASCOT_ANIMATION_PERIOD_MS
        }
        return (kotlin.math.cos((x + 1f) * kotlin.math.PI).toFloat() / 2f) + 0.5f
    }

    /**
     * 形象动画没动起来的原因（日志用）：按优先级返回
     * 第一个成立的停帧原因，全不成立返回 null 表示该动。
     * 系统动画比例只记录不拦形象动画，故不在判定内。
     */
    fun mascotAnimationBlockReason(
        islandEnabled: Boolean,
        animationEnabled: Boolean,
        powerSave: Boolean,
        suppressed: Boolean,
        attached: Boolean,
        visible: Boolean,
        idleShowing: Boolean,
    ): String? = when {
        !islandEnabled -> "island-off"
        !animationEnabled -> "switch-off"
        powerSave -> "power-save"
        suppressed -> "suppressed"
        !attached -> "window-not-attached"
        !visible -> "mascot-not-visible"
        !idleShowing -> "not-idle"
        else -> null
    }

    /**
     * 胶囊上方顶部预留（dp）：只有 Waller B 完整趴在胶囊
     * 上方需要预留，其余形象趴下沿不预留。预留按所选形象
     * 恒定存在（闲置/内容/预览都一样），不随内容来走增减，
     * 胶囊屏幕位置才恒定、形象头才不被屏幕顶裁掉。
     */
    /**
     * 常驻形象左右预留（dp）：动画摇摆 8dp + 放大 16% 时
     * 最大宽 140dp 的半边外扩约 11dp + 倾斜 7 度时
     * 高 52dp 的横向外扩约 6dp，合计约 26dp，按最大
     * 档位缩放取 28dp，大图摇摆旋转放大都不被窗口裁。
     */
    fun mascotSideReserveDp(level: Int): Int =
        kotlin.math.ceil(28 * sizeScale(level)).toInt()

    fun mascotTopReserveDp(mascot: Int, level: Int): Int =
        if (clampMascot(mascot) == MASCOT_WALLER_B) {
            (22 * sizeScale(level)).toInt()
        } else {
            0
        }

    /**
     * 窗口顶位置（px）：期望胶囊顶减顶部预留，可为负。
     * 闲置与内容同公式同结果，胶囊不跳位；微调每变一格
     * 胶囊都跟着动，没有死区。
     */
    fun windowTopPx(desiredCapsuleTopPx: Int, topReservePx: Int): Int =
        desiredCapsuleTopPx - topReservePx

    /**
     * 胶囊实际顶位置（px）：恒等于期望位置。窗口顶允许为负
     * （用户把上下微调调过头时胶囊真的跟着上移，预留区顶出
     * 屏幕外），不留一段数值变了岛却不动的死区。
     */
    fun capsuleTopPx(desiredCapsuleTopPx: Int, topReservePx: Int): Int =
        windowTopPx(desiredCapsuleTopPx, topReservePx) + topReservePx

    /**
     * 形象触摸区横向左界（占形象宽比例）：Waller B 头在
     * 左端，左界放宽到 0 不切头；其余形象取中间段，
     * 左界 20% 不挡周边下拉。按实际显示的形象判定，
     * 不按偏好（设置刚改、画面未换的一帧不误判）。
     */
    fun mascotTouchLeftFraction(displayedMascot: Int): Float =
        if (clampMascot(displayedMascot) == MASCOT_WALLER_B) 0f else 0.2f

    /** 形象触摸区纵向上界比例：Waller B 全身可点，其余只取下段。 */
    fun mascotTouchTopFraction(displayedMascot: Int): Float =
        if (clampMascot(displayedMascot) == MASCOT_WALLER_B) 0f else 0.27f

    /**
     * 同 key 同内容判定：标题、正文、朗读标记都没变就不重画、
     * 不重置计时。at 时间戳不算内容。
     */
    fun sameContent(a: Event, b: Event): Boolean =
        a.key == b.key && a.kind == b.kind &&
            a.title == b.title && a.body == b.body &&
            a.willSpeak == b.willSpeak && a.appLabel == b.appLabel

    /**
     * 已见去重指纹：不比 willSpeak。同一条通知消失后 repost，
     * 只是朗读标记变了（安静时段/音量/勾选变化）不算新内容，
     * 不重弹；与控制器种子指纹（包名+标题+正文）口径一致。
     * 当前/排队条更新仍用 sameContent，标记变了要重画声波。
     */
    fun sameSeenContent(a: Event, b: Event): Boolean =
        a.key == b.key && a.kind == b.kind &&
            a.title == b.title && a.body == b.body &&
            a.appLabel == b.appLabel

    /**
     * 全屏避让判定：状态栏从可见变不可见（竖屏全屏视频/游戏藏了
     * 状态栏）才抑制岛；状态栏回来就解除。从没见过状态栏可见时
     * 不抑制——有些机型悬浮窗拿到的 insets 一直是 0，不能误杀岛。
     */
    fun fullscreenSuppress(
        seenStatusBarVisible: Boolean,
        statusBarVisibleNow: Boolean,
        wasSuppressed: Boolean,
    ): Boolean = when {
        statusBarVisibleNow -> false
        seenStatusBarVisible -> true
        else -> wasSuppressed
    }

    // 常驻形象（boss 定可选、默认关）：闲时趴在小胶囊上，
    // 有通知/来电/音乐/充电常驻内容时让位，走了再趴回来。
    const val MASCOT_OFF = 0
    const val MASCOT_BOY = 1
    const val MASCOT_WALLER_B = 2
    const val MASCOT_CAT = 3
    const val MASCOT_PEACH = 4
    const val MASCOT_CUSTOM = 5
    const val MASCOT_DEFAULT = MASCOT_OFF
    const val MASCOT_ANIMATION_DEFAULT = true

    fun clampMascot(mascot: Int): Int = mascot.coerceIn(MASCOT_OFF, MASCOT_CUSTOM)

    /**
     * 闲置黑框调侃词：用户填了自定义词就所有形象都用它，
     * 没填（空白）才用各形象默认词。形象关不显示词。
     */
    fun mascotQuip(mascot: Int, customQuip: String): String {
        val kind = clampMascot(mascot)
        if (kind == MASCOT_OFF) return ""
        if (customQuip.isNotBlank()) return customQuip
        return when (kind) {
            MASCOT_BOY -> "光头也挡不住我帅"
            MASCOT_WALLER_B -> "趴一会儿，别吵我"
            MASCOT_CAT -> "喵，消息我盯着"
            MASCOT_PEACH -> "桃子熟了，甜得很"
            else -> "这我，帅吧"
        }
    }

    /**
     * 闲置形象此刻该不该显示：岛开着、选了形象、无当前/常驻
     * 内容、无预览、未被抑制（锁屏/横屏/全屏）、本轮未上滑
     * 收起，全部成立才显示。形象关时恒 false，闲时无窗，
     * 与没有形象功能时行为完全一致。
     */
    fun shouldShowIdleMascot(
        islandEnabled: Boolean,
        mascot: Int,
        hasShowing: Boolean,
        hasPreview: Boolean,
        suppressed: Boolean,
        dismissedThisRound: Boolean,
    ): Boolean = islandEnabled && clampMascot(mascot) != MASCOT_OFF &&
        !hasShowing && !hasPreview && !suppressed && !dismissedThisRound

    /**
     * 看门狗轮询档位：当前条/预览 1 秒，音乐常驻 5 秒，
     * 只有充电常驻/排队弹一下/闲置形象 15 秒；什么都不在
     * 返回 null 自停。闲置形象进慢档：形象被系统摘掉
     * （detached）后靠慢档对账重画回来，不必 1 秒常跑；
     * 窗口可见且只有闲置形象时也走慢档，不按孤儿快档。
     * 新当前条/预览进来时档位变小，调用方据此把已排的
     * 慢档计时提前重排，不等慢档到点才对账。
     */
    fun watchdogDelayMs(
        hasCurrentOrPreview: Boolean,
        hasMusic: Boolean,
        hasCharging: Boolean,
        hasCallOnly: Boolean = false,
        hasVisibleWindow: Boolean = false,
        hasIdleMascot: Boolean = false,
    ): Long? = when {
        hasCurrentOrPreview -> 1_000L
        // 只有来电当前条：挂断靠移除事件、续命靠活跃对账，
        // 看门狗 15 秒一查足够，不必 1 秒一查耗电整通电话。
        hasCallOnly -> 15_000L
        hasMusic -> 5_000L
        hasCharging -> 15_000L
        // 纯闲置形象（窗口可见或已被摘掉都一样）：慢档
        // 对账，detached 后 15 秒内重画回来，不 1 秒常查。
        hasIdleMascot -> 15_000L
        // 状态已空但窗口还可见（孤儿/冻结帧）：看门狗不自停，
        // 1 秒对账把可见窗口收掉。
        hasVisibleWindow -> 1_000L
        else -> null
    }

    /** 看门狗窗口对账动作：不动 / 收掉无主可见窗 / 重画预览 / 重画当前条 / 重画闲置形象。 */
    enum class WatchdogWindowAction {
        NONE, HIDE, RENDER_PREVIEW, RENDER_SHOWING, RENDER_IDLE,
    }

    /**
     * 看门狗窗口对账判定：有预览/当前条但窗口没真显示就
     * 重画——「没真显示」不只看 visibility：窗口被系统
     * 摘掉（detached）时 View 对象仍是 VISIBLE，只查
     * visibility 会漏掉、内容永不重画。刚 addView 还没
     * traversal 的附着待定期（pendingAttach，调用方按
     * 1.5 秒豁免算）不误判 detached、不另建第二窗。
     * 预览与当前条同口径（预览占屏时优先重画预览）；
     * 被抑制（锁屏/横屏/全屏）或没窗口权限不重画，恢复
     * 条件后由事件触发。闲置形象同口径：要显示但窗口
     * 没真显示（detached 仍 VISIBLE 是典型）就重画，不
     * 只做到「不收掉」——只不收的话形象被系统摘掉后
     * 永远回不来。什么内容都没有且窗口还可见（孤儿
     * 冻结帧）收掉。
     */
    fun watchdogWindowAction(
        hasPreview: Boolean,
        hasShowing: Boolean,
        idleMascotWanted: Boolean,
        windowVisible: Boolean,
        windowAttached: Boolean,
        pendingAttach: Boolean,
        suppressed: Boolean,
        canShow: Boolean,
    ): WatchdogWindowAction {
        val windowReallyShown = windowVisible && (windowAttached || pendingAttach)
        return when {
            hasPreview ->
                if (!windowReallyShown && !suppressed && canShow) {
                    WatchdogWindowAction.RENDER_PREVIEW
                } else {
                    WatchdogWindowAction.NONE
                }
            hasShowing ->
                if (!windowReallyShown && !suppressed && canShow) {
                    WatchdogWindowAction.RENDER_SHOWING
                } else {
                    WatchdogWindowAction.NONE
                }
            idleMascotWanted ->
                if (!windowReallyShown && !suppressed && canShow) {
                    WatchdogWindowAction.RENDER_IDLE
                } else {
                    WatchdogWindowAction.NONE
                }
            windowVisible -> WatchdogWindowAction.HIDE
            else -> WatchdogWindowAction.NONE
        }
    }

    /** 来电活跃名单对账间隔：移除事件是主路，对账只兜底+续命。 */
    const val CALL_RECONCILE_INTERVAL_MS = 15_000L

    /**
     * 媒体会话名单节流：通知洪泛时转发方每条都查一遍会话，
     * 岛这边 800ms 内只处理一次（调用方保留最新名单尾随处理），
     * 播放/暂停的即时性靠媒体回调本身，不靠名单轮询。
     */
    const val MEDIA_SESSIONS_THROTTLE_MS = 800L

    fun mediaSessionsDue(lastProcessedAt: Long, now: Long): Boolean =
        lastProcessedAt <= 0L || now - lastProcessedAt >= MEDIA_SESSIONS_THROTTLE_MS

    /**
     * 内部 insets 触摸区反射失败的日志限流：该回调每帧
     * 布局都可能触发，失败时不能每帧刷日志；首次记、
     * 之后 60 秒内只记一次。时钟回拨（now 早于上次）
     * 不记，等满间隔再记。
     */
    const val INSETS_FAILURE_LOG_INTERVAL_MS = 60_000L

    fun insetsFailureLogDue(lastLoggedAt: Long, now: Long): Boolean =
        lastLoggedAt <= 0L ||
            now - lastLoggedAt >= INSETS_FAILURE_LOG_INTERVAL_MS

    /**
     * 空 catch 吞掉的失败日志限流：同一位置首次记、之后
     * 60 秒内只记一次（调用方按位置记上次时刻），失败
     * 不再无声无息，也不刷屏。时钟回拨不记。
     */
    const val SWALLOWED_FAILURE_LOG_INTERVAL_MS = 60_000L

    fun swallowedFailureLogDue(
        lastLoggedAt: Long,
        now: Long,
    ): Boolean = lastLoggedAt <= 0L ||
        now - lastLoggedAt >= SWALLOWED_FAILURE_LOG_INTERVAL_MS

    /**
     * 建窗失败自恢复重试间隔（attempt 从 0 数）：2/5/15/30 秒
     * 后封顶 60 秒。常驻/形象还在等显示时按此重试，不一直
     * 不显示；成功即清零。
     */
    /** 建窗重试封顶次数：到顶停链，冷却后可重新一轮。 */
    const val MAX_WINDOW_RETRY_ATTEMPTS = 10

    fun windowRetryAllowed(attempt: Int): Boolean =
        attempt < MAX_WINDOW_RETRY_ATTEMPTS

    /**
     * 建窗重试耗尽冷却：耗尽后不是永久放弃——冷却满后
     * 下一次触发（新内容/看门狗对账）重置次数重新一轮，
     * 系统状态恢复了岛能自己回来，不等用户开关岛。
     */
    const val WINDOW_RETRY_COOLDOWN_MS = 60_000L

    fun windowRetryResetDue(
        attempt: Int,
        exhaustedAt: Long,
        now: Long,
    ): Boolean = attempt >= MAX_WINDOW_RETRY_ATTEMPTS &&
        exhaustedAt > 0L && now - exhaustedAt >= WINDOW_RETRY_COOLDOWN_MS

    fun windowRetryDelayMs(attempt: Int): Long = when {
        attempt <= 0 -> 2_000L
        attempt == 1 -> 5_000L
        attempt == 2 -> 15_000L
        attempt == 3 -> 30_000L
        else -> 60_000L
    }

    /**
     * 无封面新歌清旧封面：换了歌（key 变）且新歌没封面，
     * 旧封面必须清掉不串图；同歌元数据一时没封面不清，
     * 防封面迟到前闪一下应用图标。
     */
    fun shouldClearAlbum(
        previousMusicKey: String?,
        newMusicKey: String,
        newAlbumMissing: Boolean,
    ): Boolean = newAlbumMissing && previousMusicKey != null &&
        previousMusicKey != newMusicKey

    /**
     * 插电弹一下去重门：Manifest 电源广播与动态电量广播两路都保留
     * （进程被杀靠 Manifest 拉起），同一次插电只弹一次，
     * 拔电清标记，下次插电再弹。
     */
    class ChargingPopGate {
        var poppedThisPlug: Boolean = false
            private set

        /** 插电过渡时问：这次该不该弹。弹过就不再弹。 */
        fun tryPop(isPlugTransition: Boolean): Boolean {
            if (!isPlugTransition || poppedThisPlug) return false
            poppedThisPlug = true
            return true
        }

        fun onUnplugged() {
            poppedThisPlug = false
        }
    }

    /**
     * 岛状态机：当前一条 + 排队。音乐是常驻底态，
     * 通知/来电盖过音乐，播完（dismissCurrent）回到音乐或收起。
     * 试弹预览不进这个状态机，与真实队列隔离。
     * 排队按优先级插入（来电优先于普通，同级先到先显），
     * 上限、排队 TTL、已见去重、续命封顶都在这里，调用方传 now。
     */
    class State {
        var current: Event? = null
            private set
        var music: Event? = null
            private set
        var charging: Event? = null
            private set

        private class Queued(val event: Event, val enqueuedAt: Long, val seq: Long)

        private val queue = mutableListOf<Queued>()
        // 手动上滑收起的常驻本轮不再冒：听歌等下一首/暂停再播，充电等拔电再插。
        private val suppressedResidents = mutableSetOf<String>()
        // 手动收起的音乐快照：元数据空白→填上 key 会变，
        // 只记 key 认不出是同歌补全，靠快照比歌名/歌手，
        // 补全不复活、真切歌（非空变不同非空）才解除抑制。
        private var suppressedMusicEvent: Event? = null
        // 手动收起的来电本通不再冒：挂断移除立即清，另带滑动 TTL 兜底。
        private val suppressedCallAt = mutableMapOf<String, Long>()
        // 已见去重：存内容指纹（事件快照），同 key 同内容才抑制，
        // 内容变放行。活跃种子化已见只在控制器 seededActive 一轨
        // （provider 只给 key+指纹，拼不出事件快照），这里不再
        // 另设种子轨，避免双轨口径不一致。
        private class Seen(val event: Event, val at: Long)
        private val seen = mutableMapOf<String, Seen>()
        private var nextSeq = 0L
        private var currentSeq = 0L
        private var currentStartedAt = 0L
        private var currentFirstShownAt = 0L
        private var currentDeadlineAt: Long? = null
        var currentRenewals: Int = 0
            private set
        // 抑制暂停（锁屏/横屏/全屏）：暂停期间当前条计时与
        // 排队 TTL 冻结，不在看不见时把队列烧完；恢复时
        // 整体平移截止时刻，剩余时长原样保留。来电不冻
        // （通话照常走，靠活跃对账续命与绝对上限兜底）。
        private var pausedSince: Long? = null
        val isPaused: Boolean get() = pausedSince != null

        /** 暂停/恢复队列计时；返回有没有发生切换。 */
        fun setPaused(paused: Boolean, now: Long): Boolean {
            val since = pausedSince
            if (paused) {
                if (since != null) return false
                pausedSince = now
                return true
            }
            if (since == null) return false
            pausedSince = null
            val shift = (now - since).coerceAtLeast(0L)
            if (shift > LONG_PAUSE_DROP_MS) {
                // 锁屏/横屏久了：旧通知解锁后不再成批补弹，
                // 只留来电。短暂停仍按下面平移保留。
                if (current?.kind != Kind.CALL) current = null
                queue.removeAll { it.event.kind != Kind.CALL }
                return true
            }
            if (shift == 0L) return true
            val cur = current
            if (cur != null && cur.kind != Kind.CALL) {
                current = cur.copy(at = cur.at + shift)
                currentStartedAt += shift
                currentFirstShownAt += shift
                currentDeadlineAt = currentDeadlineAt?.plus(shift)
            }
            for (i in queue.indices) {
                val item = queue[i]
                if (item.event.kind != Kind.CALL) {
                    queue[i] = Queued(
                        item.event.copy(at = item.event.at + shift),
                        item.enqueuedAt + shift,
                        item.seq,
                    )
                }
            }
            return true
        }

        /** 暂停期间新条目的计时起点冻结在暂停时刻。 */
        private fun effectiveNow(now: Long): Long = pausedSince ?: now

        val queuedCount: Int get() = queue.size

        /** 当前应显示：通知优先，其次听歌常驻，再充电常驻。 */
        val showing: Event? get() = current ?: music ?: charging

        fun containsKey(key: String): Boolean =
            current?.key == key || queue.any { it.event.key == key }

        fun queuedKeys(): List<String> = queue.map { it.event.key }

        /** 当前/排队里某 key 的类型；不在岛上返回 null。 */
        fun kindOfKey(key: String): Kind? =
            current?.takeIf { it.key == key }?.kind
                ?: queue.firstOrNull { it.event.key == key }?.event?.kind

        /** 当前/排队里某 key 的事件；不在岛上返回 null。 */
        fun eventOfKey(key: String): Event? =
            current?.takeIf { it.key == key }
                ?: queue.firstOrNull { it.event.key == key }?.event

        /**
         * since 之后刚到的当前/排队条 key：重连对账的活跃名单
         * 是快照，快照之后刚到的通知不在名单里也不能误杀，
         * 调用方把这些 key 作为 protectedKeys 传给 retainKeys。
         */
        fun recentKeysSince(since: Long): Set<String> {
            val keys = mutableSetOf<String>()
            current?.takeIf { it.at >= since }?.let { keys.add(it.key) }
            queue.forEach {
                if (it.event.at >= since) keys.add(it.event.key)
            }
            return keys
        }

        /**
         * 来电更新（通话计时/正文变化/活跃对账确认还在通话）：
         * 换上新标题正文并把 10 分钟硬上限从此刻重新算，
         * 长通话不中途消失。willSpeak 保留旧值（对账回放
         * 不带朗读标记，不能把声波标记冲掉）。不在岛上或
         * 不是来电返回 false；内容没变也续命、返回 false
         * 表示不用重画。
         */
        fun updateCall(event: Event, now: Long): Boolean {
            val cur = current
            if (cur != null && cur.key == event.key &&
                cur.kind == Kind.CALL
            ) {
                val merged = event.copy(
                    kind = Kind.CALL,
                    willSpeak = cur.willSpeak,
                    at = cur.at,
                )
                val changed = !sameContent(cur, merged)
                current = merged
                // 更新/活跃对账确认还在通话就续命，内容没变
                // 也续：拨号器正文不带计时（恒为「通话中」）
                // 时只靠内容变化续命，长通话 10 分钟必消失。
                // 返回值仍只表示内容变没变（要不要重画）；
                // 绝对上限在 currentExpiresAt 里封顶防永驻。
                currentStartedAt = now
                currentDeadlineAt = null
                return changed
            }
            val idx = queue.indexOfFirst {
                it.event.key == event.key && it.event.kind == Kind.CALL
            }
            if (idx >= 0) {
                val old = queue[idx]
                val merged = event.copy(
                    kind = Kind.CALL,
                    willSpeak = old.event.willSpeak,
                    at = old.event.at,
                )
                queue[idx] = Queued(merged, old.enqueuedAt, old.seq)
                return !sameContent(old.event, merged)
            }
            return false
        }

        /**
         * 当前条强制收起时刻：普通条取 deadline 与露面+15 秒
         * 硬上限较小者；来电无 deadline，取露面+10 分钟硬上限。
         * 无当前条返回 null。
         */
        fun currentExpiresAt(): Long? {
            val cur = current ?: return null
            var capAt = currentStartedAt + maxCurrentMs(cur.kind)
            if (cur.kind == Kind.CALL && currentFirstShownAt > 0L) {
                capAt = min(capAt, currentFirstShownAt + CALL_ABSOLUTE_MAX_MS)
            }
            val deadline = currentDeadlineAt ?: return capAt
            return min(deadline, capAt)
        }

        /** 当前条还剩多久自灭（来电为硬上限剩余）；无当前条 null。 */
        fun dismissDelayMs(now: Long): Long? {
            val expiresAt = currentExpiresAt() ?: return null
            return (expiresAt - now).coerceAtLeast(0L)
        }

        /** 当前条是否已到期（计时丢失/睡眠暂停后靠它强制收）。 */
        fun isCurrentExpired(now: Long): Boolean {
            val cur = current ?: return false
            // 抑制暂停期间普通条不烧计时；来电照常到期兜底。
            if (isPaused && cur.kind != Kind.CALL) return false
            val expiresAt = currentExpiresAt() ?: return false
            return now >= expiresAt
        }

        /**
         * 当前条到期就强制收并顶下一条（记已见/来电抑制，
         * 同内容 repost 不复活）；没到期不动。返回有没有收。
         */
        fun expireCurrentIfDue(now: Long): Boolean {
            if (!isCurrentExpired(now)) return false
            dismissCurrent(now)
            return true
        }

        /**
         * 解锁/亮屏/打开应用对账：清到期当前条与排队过期条，
         * 队列不被一条过期条堵死。来电未到硬上限不清，
         * 排队来电豁免 TTL 不清。返回有没有变化。
         */
        fun pruneExpiredOnWake(now: Long): Boolean {
            var changed = expireCurrentIfDue(now)
            if (pruneQueue(now)) changed = true
            return changed
        }

        /**
         * 预览占屏期间顶上来的条目，预览结束才真正露面，
         * 计时从露面重新算；来电无计时不受影响。
         */
        fun restartCurrentTimer(now: Long) {
            val cur = current ?: return
            if (cur.kind == Kind.CALL) return
            val start = effectiveNow(now)
            currentStartedAt = start
            currentRenewals = 0
            currentDeadlineAt = start + SHOW_MS
        }

        /** 下一条排队普通条的过期时刻，调用方据此排清理计时；来电豁免 TTL。 */
        fun nextQueueExpiryAt(): Long? =
            if (isPaused) {
                null
            } else {
                queue.filter {
                    it.event.kind != Kind.CALL && it.enqueuedAt > 0L
                }.minOfOrNull { it.enqueuedAt + QUEUE_TTL_MS }
            }

        /**
         * 丢掉排队超 TTL 的普通条（来电豁免），返回有没有变化。
         * 丢掉的记已见：通知还活跃时同内容更新/repost 不复活
         * 重新排队堵队列，内容变了才放行。
         */
        fun pruneQueue(now: Long): Boolean {
            if (now <= 0L || isPaused) return false
            val victims = queue.filter {
                it.event.kind != Kind.CALL &&
                    it.enqueuedAt > 0L && now - it.enqueuedAt >= QUEUE_TTL_MS
            }
            if (victims.isEmpty()) return false
            queue.removeAll(victims.toSet())
            victims.forEach { markDismissed(it.event, now) }
            return true
        }

        private fun pruneSeen(now: Long) {
            if (now <= 0L) return
            seen.entries.removeAll { now - it.value.at >= SEEN_TTL_MS }
        }

        private fun pruneSuppressedCalls(now: Long) {
            if (now <= 0L) return
            suppressedCallAt.entries.removeAll {
                now - it.value >= CALL_SUPPRESS_TTL_MS
            }
        }

        private fun setCurrent(event: Event, now: Long, seq: Long) {
            current = event
            currentSeq = seq
            currentStartedAt = now
            currentFirstShownAt = now
            currentRenewals = 0
            currentDeadlineAt =
                if (event.kind == Kind.CALL) null else now + SHOW_MS
        }

        private fun insertQueued(event: Event, enqueuedAt: Long, seq: Long) {
            // 优先级高者靠前；同级按序号 FIFO，被抢占回队的旧条
            // 序号小，仍排在同级新条前面，不被挤到队尾。
            val idx = queue.indexOfFirst {
                eventPriority(it.event) < eventPriority(event) ||
                    (eventPriority(it.event) == eventPriority(event) &&
                        it.seq > seq)
            }
            val item = Queued(event, enqueuedAt, seq)
            if (idx < 0) queue.add(item) else queue.add(idx, item)
        }

        /**
         * 队列超上限淘汰：抢占回队时传 protectedSeq，被抢当前条保住，
         * 淘汰最旧排队条（非回队条，哪怕它是最旧来电）；
         * 否则丢最旧普通条，全是来电才丢最旧来电
         * （新来电进全来电满队即丢最旧来电，新条序号最大不会自淘汰）。
         */
        private fun enforceCap(now: Long, protectedSeq: Long? = null) {
            while (queue.size > MAX_QUEUE) {
                val victim = if (protectedSeq != null) {
                    queue.filter { it.seq != protectedSeq }
                        .minByOrNull { it.seq }
                } else {
                    // 充电弹一下先淘汰，不挤真实通知；其次
                    // 最旧普通条，全是来电才丢最旧来电。
                    queue.filter { it.event.key == "charging-transient" }
                        .minByOrNull { it.seq }
                        ?: queue.filter {
                            it.event.kind == Kind.NOTIFICATION
                        }.minByOrNull { it.seq }
                        ?: queue.minByOrNull { it.seq }
                } ?: return
                queue.remove(victim)
                // 被淘汰条记抑制/已见：通知还活跃时同内容更新
                // 不复活重新进队挤别人，内容变了才放行；
                // 来电记手动抑制，挂断移除清。
                markDismissed(victim.event, now)
            }
        }

        private fun markDismissed(event: Event, now: Long) {
            when {
                event.kind == Kind.CALL -> suppressedCallAt[event.key] = now
                event.kind == Kind.NOTIFICATION &&
                    event.key != "charging-transient" ->
                    seen[event.key] = Seen(event, now)
                else -> Unit
            }
        }

        private fun promote(now: Long) {
            pruneQueue(now)
            val next = if (queue.isEmpty()) null else queue.removeAt(0)
            if (next == null) {
                current = null
                currentDeadlineAt = null
                currentRenewals = 0
            } else {
                // 暂停期间顶上来的条计时冻结在暂停时刻，
                // 恢复后才开始走，不在藏着时烧完。
                setCurrent(next.event, effectiveNow(now), next.seq)
            }
        }

        /**
         * 新事件进来。IMMEDIATE 立即显示（调用方重画并按
         * dismissDelayMs 设计时，来电不计时），QUEUED 排队
         * （只更新小泡，绝不设计时，顶上来时才计时），
         * UNCHANGED 同 key 同内容或被手动抑制，不重画不重置计时，
         * DROPPED 已见同内容去重/手动收起来电/普通条进全来电满队，不弹。
         * 同 key 内容变了替换原条，不重复排队；同 key 普通→来电升级
         * 按来电处理（当前条清 deadline，排队条抢占当前普通条）；
         * 来电同 key 已在显示/排队时一律 UNCHANGED，通话计时不重弹。
         * 已见去重比内容指纹：同 key 内容变了放行，同内容 60 秒内抑制。
         * 同 key 更新续命有次数与总时长封顶，封顶后只换内容不延时。
         */
        fun offer(event: Event, now: Long = event.at): OfferResult {
            pruneQueue(now)
            pruneSeen(now)
            pruneSuppressedCalls(now)
            if (event.kind == Kind.MUSIC) {
                val suppressedMusic = suppressedMusicEvent
                if (suppressedMusic != null) {
                    if (isMusicMetadataCompletion(suppressedMusic, event)) {
                        // 同歌元数据补全：更新抑制快照到补全后
                        // 的歌名/歌手，仍不复活手动收起；之后
                        // 再变不同非空才是切歌。看门狗对账送入
                        // 同样走这里，不绕过抑制。
                        suppressedMusicEvent = event
                        suppressedResidents.remove(suppressedMusic.key)
                        suppressedResidents.add(event.key)
                        return OfferResult.UNCHANGED
                    }
                    // 真切歌/换应用：旧抑制失效，新歌正常上岛，
                    // 旧 key 不留着挡以后切回这首歌。
                    suppressedMusicEvent = null
                    suppressedResidents.removeAll { it.startsWith("music:") }
                }
                if (event.key in suppressedResidents) {
                    return OfferResult.UNCHANGED
                }
                val old = music
                if (old != null && sameContent(old, event)) return OfferResult.UNCHANGED
                music = event
                return if (current == null) OfferResult.IMMEDIATE else OfferResult.QUEUED
            }
            if (event.kind == Kind.CHARGING) {
                if (event.key in suppressedResidents) return OfferResult.UNCHANGED
                val old = charging
                if (old != null && sameContent(old, event)) return OfferResult.UNCHANGED
                charging = event
                return if (current == null && music == null) {
                    OfferResult.IMMEDIATE
                } else {
                    OfferResult.QUEUED
                }
            }
            if (event.kind == Kind.CALL && event.key in suppressedCallAt) {
                // 滑动续期：通话更新一直来就不解除，停了才按 TTL 过期。
                if (now > 0L) suppressedCallAt[event.key] = now
                return OfferResult.DROPPED
            }
            // 暂停期间普通条计时冻结在暂停时刻；来电不冻。
            val startNow = if (event.kind == Kind.CALL) now
                else effectiveNow(now)
            val cur = current
            if (cur != null && cur.key == event.key) {
                if (cur.kind != Kind.CALL && event.kind == Kind.CALL) {
                    // 同 key 普通→来电升级：替换并清 deadline，按来电处理。
                    current = event
                    currentStartedAt = now
                    currentFirstShownAt = now
                    currentRenewals = 0
                    currentDeadlineAt = null
                    return OfferResult.IMMEDIATE
                }
                if (event.kind == Kind.CALL || sameContent(cur, event)) {
                    return OfferResult.UNCHANGED
                }
                current = event
                if (currentRenewals < MAX_RENEWALS &&
                    startNow < currentStartedAt + MAX_CURRENT_MS
                ) {
                    currentRenewals++
                    currentDeadlineAt = min(
                        startNow + SHOW_MS,
                        currentStartedAt + MAX_CURRENT_MS,
                    )
                } else if (currentDeadlineAt == null ||
                    (currentDeadlineAt ?: 0L) <= startNow
                ) {
                    // 续命封顶且原计时已到点：尽快让位，不再拖。
                    currentDeadlineAt = startNow
                }
                return OfferResult.IMMEDIATE
            }
            val queuedIdx = queue.indexOfFirst { it.event.key == event.key }
            if (queuedIdx >= 0) {
                val old = queue[queuedIdx]
                if (old.event.kind != Kind.CALL && event.kind == Kind.CALL) {
                    // 排队条普通→来电升级：按来电处理，抢占当前普通条
                    // （被抢条回队保住）；当前已是来电则排到普通条前面，
                    // 且此后豁免排队 TTL。序号不变，同级先后不乱。
                    queue.removeAt(queuedIdx)
                    val curNow = current
                    if (curNow == null) {
                        setCurrent(event, now, old.seq)
                        return OfferResult.IMMEDIATE
                    }
                    if (eventPriority(event) > eventPriority(curNow)) {
                        val protectedSeq = currentSeq
                        // 被抢的是充电弹一下就直接收起不回队。
                        if (curNow.key != "charging-transient") {
                            insertQueued(
                                curNow, effectiveNow(now), protectedSeq,
                            )
                        }
                        setCurrent(event, now, old.seq)
                        enforceCap(now, protectedSeq)
                        return OfferResult.IMMEDIATE
                    }
                    insertQueued(event, old.enqueuedAt, old.seq)
                    return OfferResult.QUEUED
                }
                if (event.kind == Kind.CALL || sameContent(old.event, event)) {
                    return OfferResult.UNCHANGED
                }
                if (old.event.kind != event.kind) {
                    // 类型变了（来电→普通）按新优先级重排，TTL 起点不变。
                    queue.removeAt(queuedIdx)
                    insertQueued(event, old.enqueuedAt, old.seq)
                    return OfferResult.QUEUED
                }
                // 换内容不续排队 TTL、不改先后，防高频更新饿死别人。
                queue[queuedIdx] = Queued(event, old.enqueuedAt, old.seq)
                return OfferResult.QUEUED
            }
            // 短信双包岛侧去重：默认短信应用与系统组件各发
            // 一条，岛只弹一遍。第一条还在当前/排队/已见里
            // 就认出第二条丢掉；第一条被过滤没进岛时第二条
            // 照常弹，不因转发侧提前登记两条都丢。
            if (event.kind == Kind.NOTIFICATION &&
                event.key != "charging-transient"
            ) {
                val dualDuplicate =
                    (cur != null &&
                        isSmsDualPackageDuplicate(event, cur)) ||
                        queue.any {
                            isSmsDualPackageDuplicate(event, it.event)
                        } ||
                        seen.values.any {
                            isSmsDualPackageDuplicate(event, it.event)
                        }
                if (dualDuplicate) return OfferResult.DROPPED
            }
            if (event.kind == Kind.NOTIFICATION &&
                event.key != "charging-transient"
            ) {
                val seenEntry = seen[event.key]
                // 比内容指纹：同内容才抑制，内容变了放行。
                // 放行时不先清已见，显示后消失/移除会覆盖成新指纹；
                // 若这次因满队被丢，旧指纹留着，下次 repost 还能再试。
                if (seenEntry != null && sameSeenContent(seenEntry.event, event)) {
                    // 滑动续期（与来电抑制同口径）：活跃通知持续
                    // 同内容更新就不解除，停更满 TTL 才过期，
                    // 防淘汰/收起条 60 秒后同内容复活轮转。
                    if (now > 0L) seen[event.key] = Seen(seenEntry.event, now)
                    return OfferResult.DROPPED
                }
            }
            // 子通知迟到：同组汇总已在岛上（当前或排队）时
            // 原地替换汇总，只弹一遍真内容，不汇总子各弹。
            // 当前与排队可能各有一条同组汇总：替换一条时
            // 其余同组汇总一并摘掉并记已见，不然子弹完
            // 排队里的旧汇总还会再弹一遍。
            if (!event.isGroupSummary && event.groupKey != null) {
                fun sameGroupSummary(e: Event): Boolean =
                    e.isGroupSummary && e.key != event.key &&
                        e.packageName == event.packageName &&
                        e.groupKey == event.groupKey
                val curSummary = cur?.takeIf(::sameGroupSummary)
                val queuedSummaries = queue.filter {
                    sameGroupSummary(it.event)
                }
                fun dropQueuedSummaries() {
                    queuedSummaries.forEach {
                        markDismissed(it.event, now)
                    }
                    queue.removeAll(queuedSummaries.toSet())
                }
                if (curSummary != null &&
                    event.kind == Kind.NOTIFICATION
                ) {
                    markDismissed(curSummary, now)
                    dropQueuedSummaries()
                    setCurrent(event, startNow, currentSeq)
                    return OfferResult.IMMEDIATE
                }
                if (queuedSummaries.isNotEmpty() &&
                    event.kind == Kind.NOTIFICATION
                ) {
                    val old = queuedSummaries.first()
                    val qIdx = queue.indexOf(old)
                    queuedSummaries.forEach {
                        markDismissed(it.event, now)
                    }
                    queue.removeAll(queuedSummaries.toSet())
                    queue.add(
                        min(qIdx, queue.size),
                        Queued(event, old.enqueuedAt, old.seq),
                    )
                    return OfferResult.QUEUED
                }
                if (event.kind == Kind.CALL) {
                    // 来电摘掉同组汇总后走正常抢占，
                    // 汇总不在通话后补弹。
                    if (curSummary != null) {
                        markDismissed(curSummary, now)
                        current = null
                    }
                    dropQueuedSummaries()
                }
            }
            if (current == null) {
                setCurrent(event, startNow, nextSeq++)
                return OfferResult.IMMEDIATE
            }
            if (current!!.key == "charging-transient" &&
                event.key != "charging-transient" &&
                (event.kind == Kind.NOTIFICATION ||
                    event.kind == Kind.CALL)
            ) {
                // 真实通知/来电不排在充电弹一下后面：充电条
                // 直接让位收起（不回队、不记已见），真实条
                // 立即上岛，排队条顺序不变。
                setCurrent(event, startNow, nextSeq++)
                return OfferResult.IMMEDIATE
            }
            if (eventPriority(event) > eventPriority(current!!)) {
                // 来电抢占普通通知：被抢的按优先级回队且保住，
                // 满队时淘汰最旧排队条（非回队条）。
                val protectedSeq = currentSeq
                insertQueued(current!!, effectiveNow(now), protectedSeq)
                setCurrent(event, startNow, nextSeq++)
                enforceCap(now, protectedSeq)
                return OfferResult.IMMEDIATE
            }
            if (event.key == "charging-transient" &&
                queue.size >= MAX_QUEUE &&
                queue.none { it.event.key == "charging-transient" }
            ) {
                // 队列已满真实条：充电弹一下自己丢，
                // 不挤掉任何真实通知/来电。
                return OfferResult.DROPPED
            }
            if (event.kind == Kind.NOTIFICATION &&
                queue.size >= MAX_QUEUE &&
                queue.none { it.event.kind == Kind.NOTIFICATION }
            ) {
                // 队列全是来电，普通条挤不进去，直接丢。
                return OfferResult.DROPPED
            }
            // 新来电进全来电满队不丢新条：入队后淘汰最旧来电。
            insertQueued(event, startNow, nextSeq++)
            enforceCap(now)
            return OfferResult.QUEUED
        }

        /** 当前条结束/被划掉：下一条顶上，没有则回常驻或收起。 */
        fun dismissCurrent(now: Long = 0L): Event? {
            current?.let { markDismissed(it, now) }
            promote(now)
            return showing
        }

        /**
         * 通知被移除（用户划掉/应用撤销）时按 key 删岛：
         * 当前条被删则下一条顶上（调用方重置计时），
         * 排队条被删只刷新小泡。常驻（音乐/充电）不归这里管。
         * 手动收起的来电靠这里清抑制（挂断后下一通同 key 能再弹）。
         */
        fun removeByKey(key: String, now: Long = 0L): RemoveResult {
            pruneQueue(now)
            pruneSuppressedCalls(now)
            suppressedCallAt.remove(key)
            if (current?.key != key && queue.none { it.event.key == key }) {
                return RemoveResult.NONE
            }
            if (current?.key == key) {
                val old = current
                if (old != null && old.kind == Kind.NOTIFICATION &&
                    old.key != "charging-transient"
                ) {
                    seen[old.key] = Seen(old, now)
                }
                promote(now)
                return RemoveResult.CURRENT
            }
            val idx = queue.indexOfFirst { it.event.key == key }
            if (idx >= 0) {
                val old = queue.removeAt(idx).event
                if (old.kind == Kind.NOTIFICATION &&
                    old.key != "charging-transient"
                ) {
                    seen[old.key] = Seen(old, now)
                }
                return RemoveResult.QUEUED
            }
            return RemoveResult.NONE
        }

        /** 只删排队条（充电弹一下开关切换时用），不记已见。 */
        fun removeQueuedByKey(key: String): Boolean {
            val idx = queue.indexOfFirst { it.event.key == key }
            if (idx < 0) return false
            queue.removeAt(idx)
            return true
        }

        /**
         * 重连对账：当前/排队里不在活跃通知名单的条目是断开期间
         * 已划掉/已结束的，删掉不弹；充电弹一下是本地条，保留。
         * 当前条被删则下一条顶上。手动收起的来电只保留仍活跃的。
         */
        fun retainKeys(
            activeKeys: Set<String>,
            now: Long = 0L,
            protectedKeys: Set<String> = emptySet(),
        ): RemoveResult {
            pruneQueue(now)
            pruneSuppressedCalls(now)
            suppressedCallAt.keys.retainAll(activeKeys + protectedKeys)
            val cur = current
            val currentStale = cur != null &&
                (cur.kind == Kind.CALL || cur.kind == Kind.NOTIFICATION) &&
                cur.key != "charging-transient" && cur.key !in activeKeys &&
                cur.key !in protectedKeys
            val before = queue.size
            queue.removeAll {
                it.event.key != "charging-transient" &&
                    it.event.key !in activeKeys &&
                    it.event.key !in protectedKeys
            }
            val queuedChanged = queue.size != before
            if (currentStale) {
                promote(now)
                return RemoveResult.CURRENT
            }
            return if (queuedChanged) RemoveResult.QUEUED else RemoveResult.NONE
        }

        /**
         * 服务断开清理：当前+排队全清，普通条记已见防重连
         * repost 重复弹；来电不记抑制——正通话的来电重连
         * 回放要能重新上岛，记了抑制回放会被挡死、通话岛
         * 重连消失。手动收起的来电抑制不在当前/排队里，
         * 不受这里影响，仍不复活。常驻不在这里清。
         */
        fun clearTransientForDisconnect(now: Long) {
            current?.takeIf { it.kind != Kind.CALL }
                ?.let { markDismissed(it, now) }
            queue.forEach {
                if (it.event.kind != Kind.CALL) {
                    markDismissed(it.event, now)
                }
            }
            current = null
            queue.clear()
            currentDeadlineAt = null
            currentRenewals = 0
        }

        /**
         * 上滑手动收起常驻（听歌/充电）：本轮不再自己冒出来。
         * 听歌 key 带曲目，下一首 key 变了自然再显示；暂停再播由
         * clearMusic 清掉抑制。充电 key 固定，拔电 clearCharging 清抑制。
         */
        fun dismissResident(): Event? {
            val resident = music ?: charging ?: return showing
            suppressedResidents.add(resident.key)
            if (resident.kind == Kind.MUSIC) {
                // 留快照认元数据补全：空白歌名/歌手迟到填上
                // key 变了也认得出是同一首，不复活。
                suppressedMusicEvent = resident
                music = null
            } else {
                charging = null
            }
            return showing
        }

        fun clearMusic() {
            music = null
            suppressedMusicEvent = null
            suppressedResidents.removeAll { it.startsWith("music:") }
        }

        /** 只清音乐常驻条、保留手动抑制（断开/撤销/缓冲时用）。 */
        fun clearMusicEventKeepSuppression() {
            music = null
        }

        fun clearCharging() {
            charging = null
            suppressedResidents.removeAll { it.startsWith("charging") }
        }

        /**
         * 拔电必收：充电常驻、排队/当前充电弹一下一并清，
         * 当前弹一下被清则下一条顶上。返回弹一下的移除结果，
         * 调用方据此重画/设计时。常驻清掉不记抑制，
         * 下次插电照常弹。
         */
        fun clearChargingAll(now: Long): RemoveResult {
            clearCharging()
            return removeByKey("charging-transient", now)
        }

        /** 只清常驻条、保留手动抑制（权限撤销时用，恢复后对账再定）。 */
        fun clearResidentsKeepSuppression() {
            music = null
            charging = null
        }

        fun clearAll() {
            pausedSince = null
            current = null
            music = null
            charging = null
            queue.clear()
            suppressedResidents.clear()
            suppressedMusicEvent = null
            suppressedCallAt.clear()
            seen.clear()
            currentDeadlineAt = null
            currentRenewals = 0
        }
    }
}
