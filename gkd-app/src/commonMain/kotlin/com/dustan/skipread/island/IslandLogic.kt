package com.dustan.skipread.island

/**
 * Dust 岛纯逻辑：过滤、优先级、排队。无 Android 依赖，可单测。
 * 与通知朗读各走各的：岛看通知栏真有新消息，朗读看勾选，
 * willSpeak 只是交叉标记（显示声波还是静音），不决定弹不弹。
 */
object IslandLogic {

    enum class Kind { CALL, NOTIFICATION, MUSIC, CHARGING }

    data class Event(
        val key: String,
        val packageName: String,
        val appLabel: String,
        val title: String,
        val body: String,
        val willSpeak: Boolean,
        val kind: Kind = Kind.NOTIFICATION,
        val at: Long = 0L,
    )

    /** offer 结果：立即显示 / 排队等候 / 内容没变或被抑制，不用重画。 */
    enum class OfferResult { IMMEDIATE, QUEUED, UNCHANGED }

    /** removeByKey 结果：删的是当前条（下一条顶上）/ 排队条（只刷新小泡）/ 没找到。 */
    enum class RemoveResult { CURRENT, QUEUED, NONE }

    /** 优先级：来电 > 新通知 > 音乐常驻 > 充电常驻。数值大者优先。 */
    fun priority(kind: Kind): Int = when (kind) {
        Kind.CALL -> 4
        Kind.NOTIFICATION -> 3
        Kind.MUSIC -> 2
        Kind.CHARGING -> 1
    }

    /**
     * 只弹新提醒：常驻通知（音乐播放条、下载进度、保活）、
     * 分组汇总、进度类、自己的通知、无内容，都不弹。
     * 音乐常驻走 MediaSession，不走通知。
     * 来电也不例外：ongoing 的来电通知是通话进行中的更新，
     * 不重弹；第一次响铃的非 ongoing 来电才弹。
     */
    fun shouldShow(
        isOngoing: Boolean,
        isGroupSummary: Boolean,
        hasProgress: Boolean,
        category: String?,
        isOwnPackage: Boolean,
        hasContent: Boolean,
    ): Boolean {
        if (isOwnPackage) return false
        if (isGroupSummary) return false
        if (!hasContent) return false
        if (isOngoing) return false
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

    /** 位置微调写入与迁移返回共用同一范围，旧存储超范围也夹回来。 */
    fun clampOffsetX(xDp: Int): Int = xDp.coerceIn(-60, 60)
    fun clampOffsetY(yDp: Int): Int = yDp.coerceIn(-44, 80)

    /**
     * 同 key 同内容判定：标题、正文、朗读标记都没变就不重画、
     * 不重置计时。at 时间戳不算内容。
     */
    fun sameContent(a: Event, b: Event): Boolean =
        a.key == b.key && a.kind == b.kind &&
            a.title == b.title && a.body == b.body &&
            a.willSpeak == b.willSpeak && a.appLabel == b.appLabel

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
     */
    class State {
        var current: Event? = null
            private set
        var music: Event? = null
            private set
        var charging: Event? = null
            private set
        private val queue = mutableListOf<Event>()
        // 手动上滑收起的常驻本轮不再冒：听歌等下一首/暂停再播，充电等拔电再插。
        private val suppressedResidents = mutableSetOf<String>()
        val queuedCount: Int get() = queue.size

        /** 当前应显示：通知优先，其次听歌常驻，再充电常驻。 */
        val showing: Event? get() = current ?: music ?: charging

        fun containsKey(key: String): Boolean =
            current?.key == key || queue.any { it.key == key }

        /**
         * 新事件进来。IMMEDIATE 立即显示（调用方重画并设计时），
         * QUEUED 排队（只更新小泡，绝不设计时，顶上来时才计时），
         * UNCHANGED 同 key 同内容或被手动抑制，不重画不重置计时。
         * 同 key 内容变了替换原条，不重复排队；来电同 key 已在
         * 显示/排队时一律 UNCHANGED，通话计时文字变化不重弹。
         */
        fun offer(event: Event): OfferResult {
            if (event.kind == Kind.MUSIC) {
                if (event.key in suppressedResidents) return OfferResult.UNCHANGED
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
            val cur = current
            if (cur != null && cur.key == event.key) {
                if (event.kind == Kind.CALL || sameContent(cur, event)) {
                    return OfferResult.UNCHANGED
                }
                current = event
                return OfferResult.IMMEDIATE
            }
            val queuedIdx = queue.indexOfFirst { it.key == event.key }
            if (queuedIdx >= 0) {
                if (event.kind == Kind.CALL || sameContent(queue[queuedIdx], event)) {
                    return OfferResult.UNCHANGED
                }
                queue[queuedIdx] = event
                return OfferResult.QUEUED
            }
            if (cur == null) {
                current = event
                return OfferResult.IMMEDIATE
            }
            if (priority(event.kind) > priority(cur.kind)) {
                // 来电抢占普通通知：被抢的回队首，不丢。
                queue.add(0, cur)
                current = event
                return OfferResult.IMMEDIATE
            }
            queue.add(event)
            return OfferResult.QUEUED
        }

        /** 当前条结束/被划掉：下一条顶上，没有则回常驻或收起。 */
        fun dismissCurrent(): Event? {
            current = if (queue.isEmpty()) null else queue.removeAt(0)
            return showing
        }

        /**
         * 通知被移除（用户划掉/应用撤销）时按 key 删岛：
         * 当前条被删则下一条顶上（调用方重置计时），
         * 排队条被删只刷新小泡。常驻（音乐/充电）不归这里管。
         */
        fun removeByKey(key: String): RemoveResult {
            if (current?.key == key) {
                dismissCurrent()
                return RemoveResult.CURRENT
            }
            val idx = queue.indexOfFirst { it.key == key }
            if (idx >= 0) {
                queue.removeAt(idx)
                return RemoveResult.QUEUED
            }
            return RemoveResult.NONE
        }

        /**
         * 上滑手动收起常驻（听歌/充电）：本轮不再自己冒出来。
         * 听歌 key 带曲目，下一首 key 变了自然再显示；暂停再播由
         * clearMusic 清掉抑制。充电 key 固定，拔电 clearCharging 清抑制。
         */
        fun dismissResident(): Event? {
            val resident = music ?: charging ?: return showing
            suppressedResidents.add(resident.key)
            if (resident.kind == Kind.MUSIC) music = null else charging = null
            return showing
        }

        fun clearMusic() {
            music = null
            suppressedResidents.removeAll { it.startsWith("music:") }
        }

        fun clearCharging() {
            charging = null
            suppressedResidents.removeAll { it.startsWith("charging") }
        }

        fun clearAll() {
            current = null
            music = null
            charging = null
            queue.clear()
            suppressedResidents.clear()
        }
    }
}
