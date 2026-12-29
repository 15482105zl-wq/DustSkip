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
        if (category == "call") return true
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

    /** 岛大小倍率：默认就是原来的大小，大/超大按比例放大宽高字号。 */
    fun sizeScale(level: Int): Float = when (level) {
        1 -> 1.18f
        2 -> 1.38f
        else -> 1f
    }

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
     * 岛状态机：当前一条 + 排队。音乐是常驻底态，
     * 通知/来电盖过音乐，播完（dismissCurrent）回到音乐或收起。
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

        /**
         * 新事件进来。返回 true 表示应立即显示（换内容），
         * false 表示排队（只更新小泡条数）。
         * 同 key 重发（通知更新）替换排队/当前内容，不重复排队。
         */
        fun offer(event: Event): Boolean {
            if (event.kind == Kind.MUSIC) {
                if (event.key in suppressedResidents) return false
                music = event
                return current == null
            }
            if (event.kind == Kind.CHARGING) {
                if (event.key in suppressedResidents) return false
                charging = event
                return current == null && music == null
            }
            val cur = current
            if (cur == null) {
                current = event
                return true
            }
            if (cur.key == event.key) {
                current = event
                return true
            }
            if (priority(event.kind) > priority(cur.kind)) {
                // 来电抢占普通通知：被抢的回队首，不丢。
                queue.removeAll { it.key == event.key }
                queue.add(0, cur)
                current = event
                return true
            }
            val idx = queue.indexOfFirst { it.key == event.key }
            if (idx >= 0) queue[idx] = event else queue.add(event)
            return false
        }

        /** 当前条结束/被划掉：下一条顶上，没有则回常驻或收起。 */
        fun dismissCurrent(): Event? {
            current = if (queue.isEmpty()) null else queue.removeAt(0)
            return showing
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
