package com.dustan.skipread.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IslandLogicTest {

    private fun event(
        key: String,
        kind: IslandLogic.Kind = IslandLogic.Kind.NOTIFICATION,
        willSpeak: Boolean = false,
        title: String = "t",
        body: String = "b",
        at: Long = 0L,
    ) = IslandLogic.Event(key, "pkg.$key", key, title, body, willSpeak, kind, at)

    @Test
    fun lateChildReplacesGroupSummary() {
        fun ev(
            key: String, summary: Boolean, at: Long,
            group: String = "g1", pkg: String = "pkg.chat",
        ) = IslandLogic.Event(
            key, pkg, "chat", "t", "b", false,
            IslandLogic.Kind.NOTIFICATION, at,
            groupKey = group, isGroupSummary = summary,
        )
        val s = IslandLogic.State()
        assertTrue(immediate(s.offer(ev("sum", true, 0), 0)))
        // 子通知 2.6 秒后到：原地替换汇总，只弹一遍。
        assertTrue(
            immediate(s.offer(ev("child", false, 2600), 2600)),
        )
        assertEquals("child", s.showing?.key)
        assertEquals(0, s.queuedCount)
        // 汇总同内容 repost 不复活。
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(ev("sum", true, 2700), 2700),
        )
        // 不同组不替换。
        val s2 = IslandLogic.State()
        s2.offer(ev("sum", true, 0), 0)
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s2.offer(ev("other", false, 100, group = "g2"), 100),
        )
    }

    private fun immediate(result: IslandLogic.OfferResult) =
        result == IslandLogic.OfferResult.IMMEDIATE

    @Test
    fun filterOnlyNewAlerts() {
        fun show(
            ongoing: Boolean = false,
            summary: Boolean = false,
            progress: Boolean = false,
            category: String? = "msg",
            own: Boolean = false,
            content: Boolean = true,
            groupChildren: Boolean = false,
            dndBlocked: Boolean = false,
        ) = IslandLogic.shouldShow(
            ongoing, summary, progress, category, own, content,
            groupHasChildren = groupChildren,
            dndBlocked = dndBlocked,
        )

        assertTrue(show())
        assertFalse(show(ongoing = true)) // 音乐条/保活常驻
        // 汇总有子不弹（子自己弹）；无子汇总照常弹
        assertFalse(show(summary = true, groupChildren = true))
        assertTrue(show(summary = true))
        assertFalse(show(progress = true)) // 下载进度
        assertFalse(show(category = "transport"))
        assertFalse(show(own = true))
        assertFalse(show(content = false))
        // 来电豁免 ongoing：很多拨号器响铃即 ongoing，也要弹；
        // 同 key 去重在 State 里防通话计时更新重弹
        assertTrue(show(category = "call"))
        assertTrue(show(ongoing = true, category = "call"))
    }

    @Test
    fun groupSummaryAndDndFilters() {
        fun show(
            ongoing: Boolean = false,
            summary: Boolean = false,
            progress: Boolean = false,
            category: String? = "msg",
            content: Boolean = true,
            groupChildren: Boolean = false,
            dndBlocked: Boolean = false,
        ) = IslandLogic.shouldShow(
            ongoing, summary, progress, category,
            isOwnPackage = false, hasContent = content,
            groupHasChildren = groupChildren,
            dndBlocked = dndBlocked,
        )

        // 汇总有子不弹、无子弹；无子时其他过滤照常
        assertFalse(show(summary = true, groupChildren = true))
        assertTrue(show(summary = true, groupChildren = false))
        assertFalse(show(summary = true, ongoing = true))
        assertFalse(show(summary = true, progress = true))
        assertFalse(show(summary = true, content = false))
        assertFalse(show(summary = true, dndBlocked = true))
        // 非汇总带 groupChildren 标记不误杀
        assertTrue(show(groupChildren = true))

        // 静音渠道照常弹，与朗读同口径（念也弹）：shouldShow
        // 根本不收静音事实，静音短信不会念了却不弹。
        assertTrue(show())
        assertTrue(show(category = "call"))

        // 勿扰被拦不弹；dndBlocked 已含绕过/匹配/全拦判定，
        // 放行（false）的来电照常弹，被拦（true）连来电也不弹
        assertFalse(show(dndBlocked = true))
        assertFalse(show(dndBlocked = true, category = "call"))
        assertTrue(show(dndBlocked = false, category = "call"))
        assertTrue(
            show(dndBlocked = false, ongoing = true, category = "call"),
        )
        // 勿扰被拦的来电不弹
        assertFalse(show(dndBlocked = true, category = "call"))
    }

    @Test
    fun replayedCallDndBlockedNotOffered() {
        fun seed(
            isCall: Boolean = true,
            dndBlocked: Boolean = false,
        ) = IslandController.ActiveNotificationSeed(
            key = "call1",
            fingerprint = null,
            isCall = isCall,
            dndBlocked = dndBlocked,
        )

        // 重连/开岛回放：勿扰没拦的来电照常 offer 上岛。
        assertTrue(shouldOfferReplayedCall(seed(), alreadyOnIsland = false))
        // 勿扰被拦（种子构造时按实时口径算好）不 offer，
        // 与实时到达被拦不弹同口径；追踪登记不在此判定内。
        assertFalse(
            shouldOfferReplayedCall(
                seed(dndBlocked = true), alreadyOnIsland = false,
            ),
        )
        // 已在岛上不重复 offer；普通种子不走来电回放。
        assertFalse(shouldOfferReplayedCall(seed(), alreadyOnIsland = true))
        assertFalse(
            shouldOfferReplayedCall(
                seed(isCall = false), alreadyOnIsland = false,
            ),
        )
        // 种子默认不带勿扰拦截（旧构造/普通种子不误拦）。
        assertFalse(seed().dndBlocked)
    }

    @Test
    fun queueAndBubbleCount() {
        val s = IslandLogic.State()
        assertTrue(immediate(s.offer(event("a"))))
        // 排队返回 QUEUED：调用方只刷新小泡、不设计时，顶上来才计时
        assertEquals(IslandLogic.OfferResult.QUEUED, s.offer(event("b")))
        assertEquals(IslandLogic.OfferResult.QUEUED, s.offer(event("c")))
        assertEquals(2, s.queuedCount)
        assertEquals("b", s.dismissCurrent()?.key)
        assertEquals(1, s.queuedCount)
        assertEquals("c", s.dismissCurrent()?.key)
        assertNull(s.dismissCurrent())
    }

    @Test
    fun sameKeyUpdateDoesNotDuplicate() {
        val s = IslandLogic.State()
        s.offer(event("a"))
        s.offer(event("b"))
        // 同 key 同内容重发：不重画不重置计时
        assertEquals(IslandLogic.OfferResult.UNCHANGED, s.offer(event("b")))
        assertEquals(1, s.queuedCount)
        assertEquals(IslandLogic.OfferResult.UNCHANGED, s.offer(event("a")))
        assertEquals(1, s.queuedCount)
        // 同 key 内容变了：当前条立即更新，排队条只换内容仍排队
        assertTrue(immediate(s.offer(event("a", title = "t2"))))
        assertEquals("t2", s.current?.title)
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s.offer(event("b", body = "b2")),
        )
        assertEquals(1, s.queuedCount)
        // willSpeak 变了也算内容变了
        assertTrue(immediate(s.offer(event("a", title = "t2", willSpeak = true))))
    }

    @Test
    fun callSameKeyDoesNotReshow() {
        val s = IslandLogic.State()
        assertTrue(immediate(s.offer(event("call", IslandLogic.Kind.CALL))))
        // 通话计时文字变化同 key 重发：不重弹不重置计时
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            s.offer(event("call", IslandLogic.Kind.CALL, body = "00:12")),
        )
        assertEquals("b", s.current?.body)
    }

    @Test
    fun removeByKeyCurrentQueuedAndMissing() {
        val s = IslandLogic.State()
        s.offer(event("a"))
        s.offer(event("b"))
        s.offer(event("c"))
        // 删排队条：只少一条小泡，当前不变
        assertEquals(IslandLogic.RemoveResult.QUEUED, s.removeByKey("b"))
        assertEquals("a", s.current?.key)
        assertEquals(1, s.queuedCount)
        // 删当前条：下一条顶上
        assertEquals(IslandLogic.RemoveResult.CURRENT, s.removeByKey("a"))
        assertEquals("c", s.current?.key)
        assertEquals(0, s.queuedCount)
        // 删不存在的 key：无事发生
        assertEquals(IslandLogic.RemoveResult.NONE, s.removeByKey("nope"))
        // 删光当前条回常驻/收起
        s.offer(event("music:x", IslandLogic.Kind.MUSIC))
        assertEquals(IslandLogic.RemoveResult.CURRENT, s.removeByKey("c"))
        assertEquals("music:x", s.showing?.key)
    }

    @Test
    fun removeQueuedChargingTransientOnUnplug() {
        val s = IslandLogic.State()
        s.offer(event("a"))
        // 充电弹一下排在通知后面，拔电按 key 删掉，不再顶上来
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s.offer(event("charging-transient")),
        )
        assertEquals(
            IslandLogic.RemoveResult.QUEUED,
            s.removeByKey("charging-transient"),
        )
        assertNull(s.dismissCurrent())
    }

    @Test
    fun chargingPopGateDedupesTwoBroadcasts() {
        val gate = IslandLogic.ChargingPopGate()
        // 不是插电过渡不弹
        assertFalse(gate.tryPop(false))
        // 第一次插电弹，两路广播第二路被去重
        assertTrue(gate.tryPop(true))
        assertFalse(gate.tryPop(true))
        // 拔电清标记，下次插电再弹
        gate.onUnplugged()
        assertTrue(gate.tryPop(true))
        assertFalse(gate.tryPop(true))
    }

    @Test
    fun musicAndChargingSameContentUnchanged() {
        val s = IslandLogic.State()
        assertTrue(immediate(s.offer(event("charging", IslandLogic.Kind.CHARGING, body = "93%"))))
        // 电量没变的 BATTERY_CHANGED 不重画
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            s.offer(event("charging", IslandLogic.Kind.CHARGING, body = "93%")),
        )
        // 电量变了才更新
        assertTrue(immediate(s.offer(event("charging", IslandLogic.Kind.CHARGING, body = "94%"))))

        val m = IslandLogic.State()
        assertTrue(immediate(m.offer(event("music:pkg:song:artist:id1", IslandLogic.Kind.MUSIC))))
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            m.offer(event("music:pkg:song:artist:id1", IslandLogic.Kind.MUSIC)),
        )
        // 同名歌不同歌手/mediaId 是不同 key，要换
        assertTrue(immediate(m.offer(event("music:pkg:song:other:id2", IslandLogic.Kind.MUSIC))))
    }

    @Test
    fun callPreemptsNotificationAndMusicIsBase() {
        val s = IslandLogic.State()
        assertTrue(immediate(s.offer(event("music", IslandLogic.Kind.MUSIC))))
        assertEquals("music", s.showing?.key)
        assertTrue(immediate(s.offer(event("a"))))
        assertEquals("a", s.showing?.key)
        assertTrue(immediate(s.offer(event("call", IslandLogic.Kind.CALL))))
        assertEquals("call", s.showing?.key)
        // 被抢的 a 回队首，通话结束顶上来，之后回音乐
        assertEquals("a", s.dismissCurrent()?.key)
        assertEquals("music", s.dismissCurrent()?.key)
        s.clearMusic()
        assertNull(s.showing)
    }

    @Test
    fun priorityOrder() {
        assertTrue(
            IslandLogic.priority(IslandLogic.Kind.CALL) >
                IslandLogic.priority(IslandLogic.Kind.NOTIFICATION)
        )
        assertTrue(
            IslandLogic.priority(IslandLogic.Kind.NOTIFICATION) >
                IslandLogic.priority(IslandLogic.Kind.MUSIC)
        )
    }

    @Test
    fun chargingResidentBelowNotificationAndMusic() {
        val s = IslandLogic.State()
        assertTrue(immediate(s.offer(event("charging", IslandLogic.Kind.CHARGING))))
        assertEquals("charging", s.showing?.key)
        // 通知盖过充电常驻，完了回充电
        assertTrue(immediate(s.offer(event("a"))))
        assertEquals("a", s.showing?.key)
        assertEquals("charging", s.dismissCurrent()?.key)
        // 听歌盖过充电，暂停后回充电
        assertTrue(immediate(s.offer(event("music:x", IslandLogic.Kind.MUSIC))))
        assertEquals("music:x", s.showing?.key)
        s.clearMusic()
        assertEquals("charging", s.showing?.key)
        // 拔电收起
        s.clearCharging()
        assertNull(s.showing)
    }

    @Test
    fun manualDismissResidentSuppressesThisRound() {
        val s = IslandLogic.State()
        s.offer(event("charging", IslandLogic.Kind.CHARGING))
        assertNull(s.dismissResident())
        // 本轮充电更新不再冒，拔电再插才再显示
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            s.offer(event("charging", IslandLogic.Kind.CHARGING)),
        )
        assertNull(s.showing)
        s.clearCharging()
        assertTrue(immediate(s.offer(event("charging", IslandLogic.Kind.CHARGING))))

        val m = IslandLogic.State()
        m.offer(event("music:song1", IslandLogic.Kind.MUSIC))
        assertNull(m.dismissResident())
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            m.offer(event("music:song1", IslandLogic.Kind.MUSIC)),
        )
        // 下一首 key 变了再显示
        assertTrue(immediate(m.offer(event("music:song2", IslandLogic.Kind.MUSIC))))
        // 暂停再播：clearMusic 清抑制
        m.dismissResident()
        m.clearMusic()
        assertTrue(immediate(m.offer(event("music:song2", IslandLogic.Kind.MUSIC))))
    }

    @Test
    fun sizeScaleLevels() {
        assertTrue(IslandLogic.sizeScale(0) == 1f)
        assertTrue(IslandLogic.sizeScale(1) > 1f)
        assertTrue(IslandLogic.sizeScale(2) > IslandLogic.sizeScale(1))
        assertTrue(IslandLogic.sizeScale(99) == 1f)
    }

    @Test
    fun offsetClampSameRangeForWriteAndMigration() {
        assertEquals(-60, IslandLogic.clampOffsetX(-999))
        assertEquals(60, IslandLogic.clampOffsetX(999))
        assertEquals(0, IslandLogic.clampOffsetX(0))
        assertEquals(-44, IslandLogic.clampOffsetY(-999))
        assertEquals(80, IslandLogic.clampOffsetY(999))
        assertEquals(24, IslandLogic.clampOffsetY(24))
    }

    @Test
    fun fullscreenSuppressOnlyAfterStatusBarSeen() {
        // 见过状态栏、现在藏了：全屏，抑制
        assertTrue(IslandLogic.fullscreenSuppress(true, false, false))
        // 状态栏回来：解除
        assertFalse(IslandLogic.fullscreenSuppress(true, true, true))
        // 从没见过状态栏可见（insets 一直 0 的机型）：不误杀
        assertFalse(IslandLogic.fullscreenSuppress(false, false, false))
        // 已抑制且仍没见过可见：保持抑制
        assertTrue(IslandLogic.fullscreenSuppress(false, false, true))
    }

    @Test
    fun systemOverlayReminderNeverShows() {
        assertTrue(
            IslandLogic.isSystemOverlayReminder(
                "android",
                "\u201cDustSkip\u201d \u6b63\u5728\u5176\u4ed6\u5e94\u7528\u7684\u4e0a\u5c42\u663e\u793a",
                "",
            ),
        )
        assertTrue(
            IslandLogic.isSystemOverlayReminder(
                "com.android.systemui", "DustSkip is displaying over other apps", "",
            ),
        )
        // 普通应用消息哪怕提到上层显示也不误杀
        assertFalse(
            IslandLogic.isSystemOverlayReminder(
                "com.tencent.mm", "\u4e0a\u5c42\u663e\u793a", "",
            ),
        )
        assertFalse(
            IslandLogic.isSystemOverlayReminder("android", "\u5145\u7535\u5b8c\u6210", ""),
        )
    }

    @Test
    fun queuePriorityInsertionCallFirst() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        s.offer(event("b", at = 1000), 1000)
        s.offer(event("c", at = 1000), 1000)
        // 来电抢占当前条，被抢的按优先级回队首
        assertTrue(immediate(s.offer(event("call1", IslandLogic.Kind.CALL, at = 2000), 2000)))
        assertEquals(listOf("a", "b", "c"), s.queuedKeys())
        // 第二通来电排在普通条前面
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s.offer(event("call2", IslandLogic.Kind.CALL, at = 3000), 3000),
        )
        assertEquals(listOf("call2", "a", "b", "c"), s.queuedKeys())
        assertEquals("call2", s.dismissCurrent(4000)?.key)
        assertEquals("a", s.dismissCurrent(5000)?.key)
    }

    @Test
    fun queueCapDropsOldestOrdinary() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        for (key in listOf("b", "c", "d", "e", "f", "g")) {
            s.offer(event(key, at = 1000), 1000)
        }
        // 上限 5 条，最旧的 b 被丢
        assertEquals(5, s.queuedCount)
        assertEquals(listOf("c", "d", "e", "f", "g"), s.queuedKeys())
    }

    @Test
    fun queueFullOfCallsDropsOrdinary() {
        val s = IslandLogic.State()
        s.offer(event("call1", IslandLogic.Kind.CALL, at = 1000), 1000)
        for (i in 2..6) {
            s.offer(event("call$i", IslandLogic.Kind.CALL, at = 1000), 1000)
        }
        assertEquals(5, s.queuedCount)
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("a", at = 2000), 2000),
        )
        assertEquals(5, s.queuedCount)
    }

    @Test
    fun queueTtlExpiresStaleEntries() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        s.offer(event("b", at = 1000), 1000)
        s.offer(event("c", at = 2000), 2000)
        assertEquals(31000L, s.nextQueueExpiryAt())
        // b 排队满 30 秒过期，c 还没
        assertTrue(s.pruneQueue(31000))
        assertEquals(listOf("c"), s.queuedKeys())
        assertEquals("c", s.dismissCurrent(31000)?.key)
        // 过期条顶不上来：dismiss 时先清过期
        val s2 = IslandLogic.State()
        s2.offer(event("a", at = 1000), 1000)
        s2.offer(event("b", at = 1000), 1000)
        assertNull(s2.dismissCurrent(100000))
    }

    @Test
    fun seenDedupeAfterDismissAndRemove() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        s.dismissCurrent(2000)
        // 同 key 短时 repost 不重复弹
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("a", at = 3000), 3000),
        )
        // 已见滑动续期：3000 那次抑制续到 63000，过了才算新消息
        assertTrue(immediate(s.offer(event("a", at = 63001), 63001)))
        // 通知被划掉后同 key repost 同样去重
        val s2 = IslandLogic.State()
        s2.offer(event("x", at = 1000), 1000)
        s2.offer(event("y", at = 1000), 1000)
        assertEquals(IslandLogic.RemoveResult.QUEUED, s2.removeByKey("y", 2000))
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s2.offer(event("y", at = 3000), 3000),
        )
        // 充电弹一下不记已见，下次插电照常弹
        val s3 = IslandLogic.State()
        s3.offer(event("charging-transient", at = 1000), 1000)
        s3.dismissCurrent(2000)
        assertTrue(immediate(s3.offer(event("charging-transient", at = 3000), 3000)))
    }

    @Test
    fun manualDismissCallSuppressesUntilRemoved() {
        val s = IslandLogic.State()
        s.offer(event("call", IslandLogic.Kind.CALL, at = 1000), 1000)
        // 来电不按普通时长自灭，只剩 10 分钟硬上限兜底
        assertEquals(
            IslandLogic.CALL_MAX_CURRENT_MS - 1000L,
            s.dismissDelayMs(2000),
        )
        assertEquals(0L, s.dismissDelayMs(999999))
        s.dismissCurrent(2000)
        // 手动收起后 ongoing 更新不重弹
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("call", IslandLogic.Kind.CALL, body = "00:12", at = 3000), 3000),
        )
        // 挂断移除清抑制，下一通同 key 能再弹
        assertEquals(IslandLogic.RemoveResult.NONE, s.removeByKey("call", 4000))
        assertTrue(immediate(s.offer(event("call", IslandLogic.Kind.CALL, at = 5000), 5000)))
    }

    @Test
    fun renewalCapCountAndTotalDuration() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 0), 0)
        assertEquals(4500L, s.dismissDelayMs(0))
        // 高频更新：续命次数封顶后不再延时
        s.offer(event("a", title = "t2", at = 1000), 1000)
        s.offer(event("a", title = "t3", at = 2000), 2000)
        s.offer(event("a", title = "t4", at = 3000), 3000)
        assertEquals(3, s.currentRenewals)
        assertEquals(4500L, s.dismissDelayMs(3000))
        s.offer(event("a", title = "t5", at = 4000), 4000)
        assertEquals(3, s.currentRenewals)
        assertEquals(3500L, s.dismissDelayMs(4000))
        // 总时长封顶：续命再多次也不超过 3 倍显示时长
        val s2 = IslandLogic.State()
        s2.offer(event("a", at = 0), 0)
        s2.offer(event("a", title = "t2", at = 4000), 4000)
        s2.offer(event("a", title = "t3", at = 8000), 8000)
        s2.offer(event("a", title = "t4", at = 12000), 12000)
        assertEquals(1500L, s2.dismissDelayMs(12000))
        s2.offer(event("a", title = "t5", at = 13000), 13000)
        assertEquals(500L, s2.dismissDelayMs(13000))
    }

    @Test
    fun retainKeysPrunesStaleOnReconnect() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        s.offer(event("b", at = 1000), 1000)
        s.offer(event("c", at = 1000), 1000)
        s.offer(event("charging-transient", at = 1000), 1000)
        // a、c 断开期间已划掉，b 还在，充电弹一下是本地条保留
        assertEquals(
            IslandLogic.RemoveResult.CURRENT,
            s.retainKeys(setOf("b"), 2000),
        )
        assertEquals("b", s.current?.key)
        assertEquals(listOf("charging-transient"), s.queuedKeys())
    }

    @Test
    fun disconnectClearMarksSeen() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        s.offer(event("b", at = 1000), 1000)
        s.clearTransientForDisconnect(2000)
        assertNull(s.showing)
        // 重连后旧条目 repost 不重复弹
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("a", at = 3000), 3000),
        )
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("b", at = 3000), 3000),
        )
    }

    @Test
    fun removeQueuedTransientOnly() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        s.offer(event("charging-transient", at = 1000), 1000)
        assertTrue(s.removeQueuedByKey("charging-transient"))
        assertEquals(0, s.queuedCount)
        assertFalse(s.removeQueuedByKey("a"))
        assertEquals("a", s.current?.key)
    }

    @Test
    fun restartCurrentTimerAfterPreview() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        s.offer(event("b", at = 1000), 1000)
        s.dismissCurrent(2000)
        // b 在预览期间顶上来，预览结束才露面，计时重新算
        s.restartCurrentTimer(10000)
        assertEquals(4500L, s.dismissDelayMs(10000))
    }

    @Test
    fun islandWidthsBubbleAndSizeLevels() {
        // 360dp 窄屏：展开默认 336，有小泡缩到 300，岛+小泡不超屏
        assertEquals(336, IslandLogic.expandedWidthDp(360, 0, false))
        assertEquals(300, IslandLogic.expandedWidthDp(360, 0, true))
        assertTrue(
            IslandLogic.expandedWidthDp(360, 0, true) +
                IslandLogic.bubbleExtraDp(0, true) <= 360,
        )
        // 大/超大档展开随档位变宽，窄屏钳制不超屏
        assertTrue(IslandLogic.expandedWidthDp(360, 1, false) > 336)
        assertTrue(
            IslandLogic.expandedWidthDp(360, 2, false) >
                IslandLogic.expandedWidthDp(360, 1, false),
        )
        assertTrue(IslandLogic.expandedWidthDp(360, 2, true) +
            IslandLogic.bubbleExtraDp(2, true) <= 360)
        // 常住宽随档位，充电弹一下与常住同宽不展开
        assertEquals(240, IslandLogic.residentWidthDp(360, 0, false))
        assertTrue(IslandLogic.residentWidthDp(360, 1, false) > 240)
        assertTrue(
            IslandLogic.residentWidthDp(360, 2, false) >
                IslandLogic.residentWidthDp(360, 1, false),
        )
        assertFalse(IslandLogic.isExpanded(event("charging-transient")))
        assertTrue(IslandLogic.isExpanded(event("a")))
        assertTrue(IslandLogic.isExpanded(event("call", IslandLogic.Kind.CALL)))
        assertFalse(IslandLogic.isExpanded(event("music:x", IslandLogic.Kind.MUSIC)))
        // 左右加宽：加号放长、减号放窄，与档位并存，钳制不超屏不低于下限
        assertEquals(320, IslandLogic.expandedWidthDp(440, 0, false, -20))
        assertEquals(360, IslandLogic.expandedWidthDp(440, 0, false, 20))
        assertTrue(IslandLogic.expandedWidthDp(360, 0, true, 80) +
            IslandLogic.bubbleExtraDp(0, true) <= 360)
        assertEquals(260, IslandLogic.residentWidthDp(400, 0, false, 20))
        assertEquals(260, IslandLogic.expandedWidthDp(440, 0, false, -999))
        assertEquals(80, IslandLogic.clampWidthAdjust(999))
        assertEquals(-80, IslandLogic.clampWidthAdjust(-999))
    }

    @Test
    fun touchDirectionClassification() {
        assertEquals(IslandLogic.TouchAction.TAP, IslandLogic.touchAction(2f, -3f))
        assertEquals(
            IslandLogic.TouchAction.SWIPE_UP,
            IslandLogic.touchAction(5f, -40f),
        )
        // 上滑放宽：16dp 起、斜上滑横向不超过上滑两倍也收
        assertEquals(
            IslandLogic.TouchAction.SWIPE_UP,
            IslandLogic.touchAction(0f, -16f),
        )
        assertEquals(
            IslandLogic.TouchAction.SWIPE_UP,
            IslandLogic.touchAction(50f, -30f),
        )
        assertEquals(
            IslandLogic.TouchAction.SWIPE_UP,
            IslandLogic.touchAction(-30f, -20f),
        )
        // 横滑/下滑/横向占绝对主导不误触
        assertEquals(IslandLogic.TouchAction.IGNORE, IslandLogic.touchAction(60f, -5f))
        assertEquals(IslandLogic.TouchAction.IGNORE, IslandLogic.touchAction(0f, 40f))
        assertEquals(IslandLogic.TouchAction.IGNORE, IslandLogic.touchAction(60f, -20f))
        assertEquals(IslandLogic.TouchAction.IGNORE, IslandLogic.touchAction(0f, -15f))
        // 长按不算点按：按住超 500ms 松手不回应用；上滑不受时长影响
        assertEquals(
            IslandLogic.TouchAction.IGNORE,
            IslandLogic.touchAction(2f, -3f, durationMs = 600L),
        )
        assertEquals(
            IslandLogic.TouchAction.TAP,
            IslandLogic.touchAction(2f, -3f, durationMs = 300L),
        )
        assertEquals(
            IslandLogic.TouchAction.SWIPE_UP,
            IslandLogic.touchAction(0f, -40f, durationMs = 900L),
        )
    }

    @Test
    fun seenSlidingRenewalBlocksRevival() {
        val s = IslandLogic.State()
        s.offer(event("a", title = "t1", at = 1000), 1000)
        s.dismissCurrent(2000)
        // 50 秒后同内容更新被抑制并滑动续期
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("a", title = "t1", at = 52_000), 52_000),
        )
        // 距首次已见超 60 秒，但距上次续期只有 50 秒，仍抑制不复活
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("a", title = "t1", at = 102_000), 102_000),
        )
        // 内容变了放行
        assertTrue(
            immediate(s.offer(event("a", title = "t2", at = 103_000), 103_000)),
        )
    }

    @Test
    fun fullQueueCallPreemptPreservesReturnedEvictsOldestQueued() {
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        for (key in listOf("b", "c", "d", "e", "f")) {
            s.offer(event(key, at = 1000), 1000)
        }
        assertEquals(5, s.queuedCount)
        // 满队来电抢占：被抢的 a 回队保住，淘汰最旧排队条 b（非回队条）
        assertTrue(
            immediate(s.offer(event("call", IslandLogic.Kind.CALL, at = 2000), 2000)),
        )
        assertEquals("call", s.current?.key)
        assertEquals(listOf("a", "c", "d", "e", "f"), s.queuedKeys())
        assertEquals("a", s.dismissCurrent(3000)?.key)
    }

    @Test
    fun allCallQueueNewCallDropsOldestCall() {
        val s = IslandLogic.State()
        s.offer(event("call1", IslandLogic.Kind.CALL, at = 1000), 1000)
        for (i in 2..6) {
            s.offer(event("call$i", IslandLogic.Kind.CALL, at = 1000), 1000)
        }
        assertEquals(5, s.queuedCount)
        // 全来电满队新来电不丢新条，丢最旧来电 call2
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s.offer(event("call7", IslandLogic.Kind.CALL, at = 2000), 2000),
        )
        assertEquals(5, s.queuedCount)
        assertEquals(
            listOf("call3", "call4", "call5", "call6", "call7"),
            s.queuedKeys(),
        )
        assertEquals("call1", s.current?.key)
    }

    @Test
    fun seenDedupeComparesContentFingerprint() {
        val s = IslandLogic.State()
        s.offer(event("a", title = "t1", at = 1000), 1000)
        s.dismissCurrent(2000)
        // 同 key 同内容 60 秒内抑制
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("a", title = "t1", at = 3000), 3000),
        )
        // 同 key 内容变了放行，不等 TTL
        assertTrue(immediate(s.offer(event("a", title = "t2", at = 4000), 4000)))
        assertEquals("t2", s.current?.title)
        s.dismissCurrent(5000)
        // 新指纹同内容抑制，正文变了再放行
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("a", title = "t2", at = 6000), 6000),
        )
        assertTrue(
            immediate(s.offer(event("a", title = "t2", body = "b2", at = 7000), 7000)),
        )
    }

    @Test
    fun seenFingerprintIgnoresWillSpeak() {
        val s = IslandLogic.State()
        s.offer(event("a", willSpeak = false, at = 1000), 1000)
        s.dismissCurrent(2000)
        // 同内容只是朗读标记变了：已见抑制，不重弹
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("a", willSpeak = true, at = 3000), 3000),
        )
        // 内容真变了放行
        assertTrue(
            immediate(
                s.offer(event("a", title = "t2", willSpeak = true, at = 4000), 4000),
            ),
        )
    }

    @Test
    fun currentHardLifetimeCapAndExpire() {
        // 普通条：deadline 到期强制收，下一条顶上重新计时
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        s.offer(event("b", at = 1000), 1000)
        assertFalse(s.isCurrentExpired(5499))
        assertTrue(s.isCurrentExpired(5500))
        assertTrue(s.expireCurrentIfDue(60_000))
        // b 排队超 TTL 已被清，不弹旧消息，队列不堵
        assertNull(s.current)
        assertEquals(0, s.queuedCount)
        assertFalse(s.expireCurrentIfDue(61_000))

        // 续命也超不过 15 秒硬上限
        val s2 = IslandLogic.State()
        s2.offer(event("a", at = 0), 0)
        s2.offer(event("a", title = "t2", at = 4000), 4000)
        s2.offer(event("a", title = "t3", at = 8000), 8000)
        s2.offer(event("a", title = "t4", at = 12000), 12000)
        assertEquals(1500L, s2.dismissDelayMs(12000))
        assertTrue(s2.isCurrentExpired(15_000))

        // 来电：10 分钟硬上限前不收，到上限强制收且同 key
        // 更新走抑制不复活，挂断移除后下一通能弹
        val s3 = IslandLogic.State()
        s3.offer(event("call", IslandLogic.Kind.CALL, at = 1000), 1000)
        assertFalse(s3.expireCurrentIfDue(1000 + IslandLogic.CALL_MAX_CURRENT_MS - 1))
        assertTrue(s3.expireCurrentIfDue(1000 + IslandLogic.CALL_MAX_CURRENT_MS))
        assertNull(s3.current)
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s3.offer(
                event("call", IslandLogic.Kind.CALL, body = "10:00", at = 700_000),
                700_000,
            ),
        )
        s3.removeByKey("call", 701_000)
        assertTrue(
            immediate(
                s3.offer(event("call", IslandLogic.Kind.CALL, at = 702_000), 702_000),
            ),
        )
    }

    @Test
    fun wakePruneClearsExpiredCurrentAndQueue() {
        // 解锁对账：当前条过期收掉，排队未过期条顶上重新计时，
        // 排队过期条清掉
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        s.offer(event("old", at = 1000), 1000)
        s.offer(event("fresh", at = 26_000), 26_000)
        assertTrue(s.pruneExpiredOnWake(32_000))
        assertEquals("fresh", s.current?.key)
        assertEquals(4500L, s.dismissDelayMs(32_000))
        assertEquals(0, s.queuedCount)

        // 来电当前条未到硬上限不清，排队来电不清
        val s2 = IslandLogic.State()
        s2.offer(event("call1", IslandLogic.Kind.CALL, at = 1000), 1000)
        s2.offer(event("call2", IslandLogic.Kind.CALL, at = 1000), 1000)
        s2.offer(event("b", at = 1000), 1000)
        assertTrue(s2.pruneExpiredOnWake(100_000))
        assertEquals("call1", s2.current?.key)
        assertEquals(listOf("call2"), s2.queuedKeys())
        assertFalse(s2.pruneExpiredOnWake(101_000))
    }

    @Test
    fun evictedAndPrunedDoNotResurrect() {
        // 满队淘汰最旧排队条 b：同内容更新不复活，内容变放行排队
        val s = IslandLogic.State()
        s.offer(event("a", at = 1000), 1000)
        for (key in listOf("b", "c", "d", "e", "f")) {
            s.offer(event(key, at = 1000), 1000)
        }
        s.offer(event("g", at = 2000), 2000)
        assertEquals(listOf("c", "d", "e", "f", "g"), s.queuedKeys())
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("b", at = 3000), 3000),
        )
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s.offer(event("b", title = "t2", at = 4000), 4000),
        )

        // 排队 TTL 过期清掉的同内容不复活
        val s2 = IslandLogic.State()
        s2.offer(event("a", at = 1000), 1000)
        s2.offer(event("b", at = 1000), 1000)
        assertTrue(s2.pruneQueue(32_000))
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s2.offer(event("b", at = 33_000), 33_000),
        )

        // 全来电满队淘汰最旧来电：同 key 更新走抑制不复活
        val s3 = IslandLogic.State()
        s3.offer(event("call1", IslandLogic.Kind.CALL, at = 1000), 1000)
        for (i in 2..6) {
            s3.offer(event("call$i", IslandLogic.Kind.CALL, at = 1000), 1000)
        }
        s3.offer(event("call7", IslandLogic.Kind.CALL, at = 2000), 2000)
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s3.offer(event("call2", IslandLogic.Kind.CALL, at = 3000), 3000),
        )
    }

    @Test
    fun clearChargingAllOnUnplug() {
        // 常驻 + 当前弹一下时真实通知直接抢占弹一下（不越级
        // 占屏），拔电只清常驻，真实条继续显示。
        val s = IslandLogic.State()
        s.offer(event("charging", IslandLogic.Kind.CHARGING, at = 1000), 1000)
        s.offer(event("charging-transient", at = 1000), 1000)
        assertTrue(immediate(s.offer(event("a", at = 1000), 1000)))
        assertEquals(
            IslandLogic.RemoveResult.NONE,
            s.clearChargingAll(2000),
        )
        assertNull(s.charging)
        assertEquals("a", s.current?.key)
        // 当前弹一下没被抢占时拔电一并清掉。
        val s0 = IslandLogic.State()
        s0.offer(event("charging-transient", at = 1000), 1000)
        assertEquals(
            IslandLogic.RemoveResult.CURRENT,
            s0.clearChargingAll(2000),
        )
        assertNull(s0.showing)

        // 常驻 + 排队弹一下：拔电清排队，当前条不动
        val s2 = IslandLogic.State()
        s2.offer(event("a", at = 1000), 1000)
        s2.offer(event("charging", IslandLogic.Kind.CHARGING, at = 1000), 1000)
        s2.offer(event("charging-transient", at = 1000), 1000)
        assertEquals(
            IslandLogic.RemoveResult.QUEUED,
            s2.clearChargingAll(2000),
        )
        assertNull(s2.charging)
        assertEquals("a", s2.current?.key)
        assertEquals(0, s2.queuedCount)
        // 下次插电照常弹，不记抑制
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s2.offer(event("charging-transient", at = 3000), 3000),
        )
    }

    @Test
    fun queuedCallExemptFromQueueTtl() {
        val s = IslandLogic.State()
        s.offer(event("call1", IslandLogic.Kind.CALL, at = 1000), 1000)
        s.offer(event("call2", IslandLogic.Kind.CALL, at = 1000), 1000)
        s.offer(event("b", at = 1000), 1000)
        // 过期时刻只算普通条 b，来电 call2 不计
        assertEquals(31000L, s.nextQueueExpiryAt())
        assertTrue(s.pruneQueue(100000))
        assertEquals(listOf("call2"), s.queuedKeys())
        assertNull(s.nextQueueExpiryAt())
        assertFalse(s.pruneQueue(1_000_000))
        // 排再久来电也顶得上来
        assertEquals("call2", s.dismissCurrent(1_000_000)?.key)
    }

    @Test
    fun sameKeyOrdinaryUpgradesToCall() {
        // 当前条升级：替换、清 deadline，按来电硬上限
        val s = IslandLogic.State()
        s.offer(event("a", at = 0), 0)
        assertEquals(4500L, s.dismissDelayMs(0))
        assertTrue(
            immediate(
                s.offer(event("a", IslandLogic.Kind.CALL, title = "来电", at = 1000), 1000),
            ),
        )
        assertEquals(IslandLogic.Kind.CALL, s.current?.kind)
        assertEquals(IslandLogic.Kind.CALL, s.kindOfKey("a"))
        assertEquals(0L, s.dismissDelayMs(999999))
        // 升级后同 key 来电更新仍不重弹
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            s.offer(event("a", IslandLogic.Kind.CALL, body = "00:12", at = 2000), 2000),
        )

        // 排队条升级：抢占当前普通条，被抢条回队
        val s2 = IslandLogic.State()
        s2.offer(event("x", at = 1000), 1000)
        s2.offer(event("a", at = 1000), 1000)
        s2.offer(event("b", at = 1000), 1000)
        assertTrue(
            immediate(s2.offer(event("a", IslandLogic.Kind.CALL, at = 2000), 2000)),
        )
        assertEquals("a", s2.current?.key)
        assertEquals(IslandLogic.Kind.CALL, s2.current?.kind)
        assertEquals(0L, s2.dismissDelayMs(999999))
        assertEquals(listOf("x", "b"), s2.queuedKeys())
        assertEquals("x", s2.dismissCurrent(3000)?.key)

        // 当前已是来电时排队条升级：排到普通条前面，豁免 TTL
        val s3 = IslandLogic.State()
        s3.offer(event("call1", IslandLogic.Kind.CALL, at = 1000), 1000)
        s3.offer(event("a", at = 1000), 1000)
        s3.offer(event("b", at = 1000), 1000)
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s3.offer(event("a", IslandLogic.Kind.CALL, at = 2000), 2000),
        )
        assertEquals(listOf("a", "b"), s3.queuedKeys())
        assertTrue(s3.pruneQueue(100000))
        assertEquals(listOf("a"), s3.queuedKeys())
        assertEquals("a", s3.dismissCurrent(100000)?.key)
        assertEquals(0L, s3.dismissDelayMs(999999))
    }

    @Test
    fun suppressedCallKeysExpireWithSlidingTtl() {
        val s = IslandLogic.State()
        s.offer(event("call", IslandLogic.Kind.CALL, at = 1000), 1000)
        s.dismissCurrent(2000)
        val ttl = IslandLogic.CALL_SUPPRESS_TTL_MS
        // TTL 内同 key 更新抑制并滑动续期，通话中不重弹
        val t1 = 2000 + ttl - 1
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("call", IslandLogic.Kind.CALL, body = "00:12", at = t1), t1),
        )
        val t2 = t1 + ttl - 1
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("call", IslandLogic.Kind.CALL, body = "05:12", at = t2), t2),
        )
        // 更新停了满 TTL（移除事件漏了）自动解除，下一通同 key 能弹
        val t3 = t2 + ttl
        assertTrue(
            immediate(s.offer(event("call", IslandLogic.Kind.CALL, at = t3), t3)),
        )
    }

    @Test
    fun extremeNarrowScreenWidthInvariant() {
        // 下限不覆盖上限：极窄屏岛缩窄，小泡不裁
        assertEquals(140, IslandLogic.expandedWidthDp(200, 0, true))
        assertEquals(84, IslandLogic.residentWidthDp(200, 0, true))
        assertEquals(60, IslandLogic.expandedWidthDp(120, 0, true))
        assertEquals(0, IslandLogic.expandedWidthDp(50, 0, true))
        assertEquals(0, IslandLogic.residentWidthDp(50, 0, true))
        // 不变量：宽度非负，屏宽够放小泡时岛+小泡不超屏
        for (screen in listOf(60, 80, 100, 120, 160, 200, 240, 320, 360, 440)) {
            for (level in 0..2) {
                for (bubble in listOf(false, true)) {
                    for (adjust in listOf(-80, 0, 80)) {
                        val bubbleDp = IslandLogic.bubbleExtraDp(level, bubble)
                        val expanded =
                            IslandLogic.expandedWidthDp(screen, level, bubble, adjust)
                        val resident =
                            IslandLogic.residentWidthDp(screen, level, bubble, adjust)
                        assertTrue(expanded >= 0)
                        assertTrue(resident >= 0)
                        assertTrue(expanded + bubbleDp <= screen)
                        assertTrue(resident + bubbleDp <= screen)
                    }
                }
            }
        }
    }

    @Test
    fun mediaSessionSelectionAndStates() {
        // 多会话选正在播放且最近更新的
        assertEquals(
            2,
            IslandLogic.selectPlayingIndex(
                listOf(2, 3, 3),
                listOf(100L, 200L, 300L),
            ),
        )
        assertEquals(
            -1,
            IslandLogic.selectPlayingIndex(listOf(2, 6), listOf(100L, 200L)),
        )
        // 缓冲是过渡状态不清抑制，暂停/停止是真结束
        assertTrue(IslandLogic.isTransientPlaybackState(6))
        assertFalse(IslandLogic.isTransientPlaybackState(2))
        assertTrue(IslandLogic.isEndedPlaybackState(2))
        assertTrue(IslandLogic.isEndedPlaybackState(1))
        assertFalse(IslandLogic.isEndedPlaybackState(6))
    }

    @Test
    fun mascotDefaultOffAndClamp() {
        // 常驻形象默认关：没选过就是关，闲时无窗与旧版一致
        assertEquals(IslandLogic.MASCOT_OFF, IslandLogic.MASCOT_DEFAULT)
        assertTrue(IslandLogic.MASCOT_ANIMATION_DEFAULT)
        assertEquals(0, IslandLogic.clampMascot(-1))
        assertEquals(5, IslandLogic.clampMascot(99))
        assertEquals(2, IslandLogic.clampMascot(IslandLogic.MASCOT_WALLER_B))
    }

    @Test
    fun mascotQuipCustomWinsForEveryKind() {
        // 填了自定义词：每个形象都显示它，不只自定义形象
        for (kind in IslandLogic.MASCOT_BOY..IslandLogic.MASCOT_CUSTOM) {
            assertEquals(
                "进来了几个",
                IslandLogic.mascotQuip(kind, "进来了几个"),
            )
        }
        // 没填/空白：各形象默认词
        assertEquals(
            "趴一会儿，别吵我",
            IslandLogic.mascotQuip(IslandLogic.MASCOT_WALLER_B, ""),
        )
        assertEquals(
            "喵，消息我盯着",
            IslandLogic.mascotQuip(IslandLogic.MASCOT_CAT, "  "),
        )
        assertEquals(
            "这我，帅吧",
            IslandLogic.mascotQuip(IslandLogic.MASCOT_CUSTOM, ""),
        )
        // 形象关不显示词
        assertEquals("", IslandLogic.mascotQuip(IslandLogic.MASCOT_OFF, "x"))
    }

    @Test
    fun mascotSideReserveCoversAnimationAtEveryLevel() {
        // 摇摆 8 + 放大外扩 11.2 + 倾斜外扩约 6.3（dp，
        // 未缩放）合计约 25.5，左右预留每档都要盖住。
        for (level in 0..2) {
            val need = 25.5 * IslandLogic.sizeScale(level)
            assertTrue(
                IslandLogic.mascotSideReserveDp(level) >= need,
            )
        }
        assertEquals(28, IslandLogic.mascotSideReserveDp(0))
        assertTrue(
            IslandLogic.mascotSideReserveDp(2) >
                IslandLogic.mascotSideReserveDp(0),
        )
    }

    @Test
    fun idleMascotVisibilityMatrix() {
        fun show(
            enabled: Boolean = true,
            mascot: Int = IslandLogic.MASCOT_BOY,
            showing: Boolean = false,
            preview: Boolean = false,
            suppressed: Boolean = false,
            dismissed: Boolean = false,
        ) = IslandLogic.shouldShowIdleMascot(
            enabled, mascot, showing, preview, suppressed, dismissed,
        )
        // 岛开、选了形象、闲着：趴岛上
        assertTrue(show())
        assertTrue(show(mascot = IslandLogic.MASCOT_PEACH))
        // 形象关恒不显示（默认状态与 test12 闲时无窗一致）
        assertFalse(show(mascot = IslandLogic.MASCOT_OFF))
        // 岛关不显示
        assertFalse(show(enabled = false))
        // 通知/来电/音乐/充电常驻在时让位，预览在时让位
        assertFalse(show(showing = true))
        assertFalse(show(preview = true))
        // 锁屏/横屏/全屏抑制不显示
        assertFalse(show(suppressed = true))
        // 上滑收起本轮不显示，通知或开关变化恢复由控制器清标记
        assertFalse(show(dismissed = true))
    }

    private fun musicEvent(
        title: String,
        artist: String,
        pkg: String = "com.music",
    ) = IslandLogic.Event(
        key = "music:$pkg:$title:$artist",
        packageName = pkg,
        appLabel = "Music",
        title = title,
        body = artist,
        willSpeak = false,
        kind = IslandLogic.Kind.MUSIC,
    )

    @Test
    fun musicMetadataCompletionDoesNotReviveDismissed() {
        // 歌名/歌手空白时上岛、手动收起，元数据补全 key 变了
        // 也不复活（看门狗对账送入同一条 offer 路径）。
        val m = IslandLogic.State()
        assertTrue(immediate(m.offer(musicEvent("", ""))))
        assertNull(m.dismissResident())
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            m.offer(musicEvent("Song", "Singer")),
        )
        assertNull(m.showing)
        // 补全后再同内容刷新仍不复活
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            m.offer(musicEvent("Song", "Singer")),
        )
        assertNull(m.showing)
        // 非空变不同非空是真切歌，正常上岛
        assertTrue(immediate(m.offer(musicEvent("Next", "Singer"))))
        assertEquals("Next", m.showing?.title)
    }

    @Test
    fun musicMetadataPartialCompletionAndTrackChange() {
        // 只缺歌手：歌手补上算补全；歌名变了算切歌
        val m = IslandLogic.State()
        m.offer(musicEvent("Song", ""))
        m.dismissResident()
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            m.offer(musicEvent("Song", "Singer")),
        )
        assertNull(m.showing)
        assertTrue(immediate(m.offer(musicEvent("Other", "Singer"))))

        // 只缺歌名：歌名补上算补全；歌手变了算切歌
        val n = IslandLogic.State()
        n.offer(musicEvent("", "Singer"))
        n.dismissResident()
        assertEquals(
            IslandLogic.OfferResult.UNCHANGED,
            n.offer(musicEvent("Song", "Singer")),
        )
        assertTrue(immediate(n.offer(musicEvent("Song", "Other"))))

        // 换应用哪怕旧的空白也不是补全，新应用正常上岛
        val o = IslandLogic.State()
        o.offer(musicEvent("", "", pkg = "com.a"))
        o.dismissResident()
        assertTrue(
            immediate(o.offer(musicEvent("Song", "Singer", pkg = "com.b"))),
        )

        // 补全判定本身：相同算补全，非空变空白不算补全
        assertTrue(
            IslandLogic.isMusicMetadataCompletion(
                musicEvent("Song", "Singer"),
                musicEvent("Song", "Singer"),
            ),
        )
        assertFalse(
            IslandLogic.isMusicMetadataCompletion(
                musicEvent("Song", "Singer"),
                musicEvent("", ""),
            ),
        )
        // 显示中的音乐补全判定为真，控制器据此不清除
        // 闲置形象上滑收起标记（只更新显示内容）。
        assertTrue(
            IslandLogic.isMusicMetadataCompletion(
                musicEvent("", ""),
                musicEvent("Song", "Singer"),
            ),
        )
    }

    @Test
    fun waveAndMascotAnimationGates() {
        // 声波：说话中、非省电、系统动画开，三者齐才跑；
        // 关省电后 speaking 仍真即可恢复，不等下一首。
        assertTrue(IslandLogic.shouldStartWave(true, false, true))
        assertFalse(IslandLogic.shouldStartWave(true, true, true))
        assertFalse(IslandLogic.shouldStartWave(true, false, false))
        assertFalse(IslandLogic.shouldStartWave(false, false, true))
        // 形象手动帧：只看开关与省电，系统动画比例不拦
        // （声波上面仍要求系统动画开，两者口径不同）。
        assertTrue(IslandLogic.shouldStartMascotAnimation(true, false))
        assertFalse(IslandLogic.shouldStartMascotAnimation(true, true))
        assertFalse(IslandLogic.shouldStartMascotAnimation(false, false))
    }

    @Test
    fun mascotFramePhaseByElapsedTime() {
        // A 呼吸浮动：半周期 1400ms，2.8 秒一圈。
        assertEquals(1400L, IslandLogic.MASCOT_ANIMATION_PERIOD_MS)
        assertEquals(2.5f, IslandLogic.MASCOT_LIFT_DP, 0.001f)
        assertEquals(0.015f, IslandLogic.MASCOT_SCALE_AMPLITUDE, 0.0001f)
        // 起点 0、半周期峰值 1、整周期回 0，往返对称。
        assertEquals(0f, IslandLogic.mascotFramePhase(0), 0.001f)
        assertEquals(1f, IslandLogic.mascotFramePhase(1400), 0.001f)
        assertEquals(0f, IslandLogic.mascotFramePhase(2800), 0.001f)
        assertEquals(
            IslandLogic.mascotFramePhase(700),
            IslandLogic.mascotFramePhase(2100),
            0.001f,
        )
        assertEquals(0.5f, IslandLogic.mascotFramePhase(700), 0.001f)
        // 负时间与超周期都落回同一相位，不越界。
        assertEquals(
            IslandLogic.mascotFramePhase(700),
            IslandLogic.mascotFramePhase(700 - 2800),
            0.001f,
        )
        assertEquals(
            IslandLogic.mascotFramePhase(700),
            IslandLogic.mascotFramePhase(700 + 2800 * 10),
            0.001f,
        )
        // 约 15fps。
        assertEquals(66L, IslandLogic.MASCOT_FRAME_INTERVAL_MS)
    }

    @Test
    fun mascotAnimationBlockReasons() {
        fun reason(
            island: Boolean = true,
            switch: Boolean = true,
            save: Boolean = false,
            suppressed: Boolean = false,
            attached: Boolean = true,
            visible: Boolean = true,
            idle: Boolean = true,
        ) = IslandLogic.mascotAnimationBlockReason(
            island, switch, save, suppressed, attached, visible, idle,
        )
        // 全满足该动（系统动画比例不在判定内，关着也动）。
        assertEquals(null, reason())
        assertEquals("island-off", reason(island = false))
        assertEquals("switch-off", reason(switch = false))
        assertEquals("power-save", reason(save = true))
        assertEquals("suppressed", reason(suppressed = true))
        assertEquals("window-not-attached", reason(attached = false))
        assertEquals("mascot-not-visible", reason(visible = false))
        assertEquals("not-idle", reason(idle = false))
        // 优先级：关岛先于省电，省电先于抑制。
        assertEquals("island-off", reason(island = false, save = true))
        assertEquals("power-save", reason(save = true, suppressed = true))
    }

    @Test
    fun mascotLocalBlockReasonsAndFallbackCadence() {
        fun local(
            generation: Boolean = true,
            switchCache: Boolean = true,
            suppressedCache: Boolean = false,
            attached: Boolean = true,
            visible: Boolean = true,
            idle: Boolean = true,
        ) = IslandLogic.mascotLocalBlockReason(
            generation, switchCache, suppressedCache,
            attached, visible, idle,
        )
        // 本地标志全满足该动，每帧不查系统。
        assertEquals(null, local())
        assertEquals("stale-generation", local(generation = false))
        assertEquals("switch-off", local(switchCache = false))
        assertEquals("suppressed", local(suppressedCache = true))
        assertEquals("window-not-attached", local(attached = false))
        assertEquals("mascot-not-visible", local(visible = false))
        assertEquals("not-idle", local(idle = false))
        // 优先级：代次先于开关，开关先于抑制。
        assertEquals(
            "stale-generation",
            local(generation = false, switchCache = false),
        )
        assertEquals(
            "switch-off",
            local(switchCache = false, suppressedCache = true),
        )
        // 兜底实查约 1 秒一次：30 帧乘 33ms，只在整点触发。
        assertEquals(30, IslandLogic.MASCOT_FALLBACK_EVERY_FRAMES)
        assertFalse(IslandLogic.mascotFallbackDue(0))
        assertFalse(IslandLogic.mascotFallbackDue(1))
        assertFalse(IslandLogic.mascotFallbackDue(29))
        assertTrue(IslandLogic.mascotFallbackDue(30))
        assertFalse(IslandLogic.mascotFallbackDue(31))
        assertTrue(IslandLogic.mascotFallbackDue(60))
        assertFalse(IslandLogic.mascotFallbackDue(-30))
    }

    @Test
    fun topReserveKeepsCapsuleConstantAtNegativeOffset() {
        // 只有 Waller B 有顶部预留，随大小档位缩放
        assertEquals(
            22,
            IslandLogic.mascotTopReserveDp(IslandLogic.MASCOT_WALLER_B, 0),
        )
        assertTrue(
            IslandLogic.mascotTopReserveDp(IslandLogic.MASCOT_WALLER_B, 2) > 22,
        )
        assertEquals(
            0,
            IslandLogic.mascotTopReserveDp(IslandLogic.MASCOT_BOY, 0),
        )
        assertEquals(
            0,
            IslandLogic.mascotTopReserveDp(IslandLogic.MASCOT_OFF, 0),
        )
        // 负偏移 -44：期望胶囊顶 30-44=-14，窗口顶为负，
        // 胶囊真的跟着上移（无死区：数值变岛就动）；
        // 闲置/内容同公式同位置不跳位。
        assertEquals(-36, IslandLogic.windowTopPx(-14, 22))
        assertEquals(-14, IslandLogic.capsuleTopPx(-14, 22))
        // 偏移 -8：期望 22，窗口顶 0，胶囊正好 22
        assertEquals(0, IslandLogic.windowTopPx(22, 22))
        assertEquals(22, IslandLogic.capsuleTopPx(22, 22))
        // 默认偏移：期望 30，窗口上移预留，胶囊仍在 30
        assertEquals(8, IslandLogic.windowTopPx(30, 22))
        assertEquals(30, IslandLogic.capsuleTopPx(30, 22))
        // 无预留（其余形象/关）：负偏移胶囊同样上移不钳制
        assertEquals(-14, IslandLogic.windowTopPx(-14, 0))
        assertEquals(-14, IslandLogic.capsuleTopPx(-14, 0))
        assertEquals(30, IslandLogic.capsuleTopPx(30, 0))
    }

    @Test
    fun mascotTouchAreaByDisplayedKind() {
        // Waller B 头在左端：横向左界放宽到 0、纵向全高可点
        assertTrue(
            IslandLogic.mascotTouchLeftFraction(
                IslandLogic.MASCOT_WALLER_B,
            ) == 0f,
        )
        assertTrue(
            IslandLogic.mascotTouchTopFraction(
                IslandLogic.MASCOT_WALLER_B,
            ) == 0f,
        )
        // 其余形象取中间段/下段，不挡周边
        assertTrue(
            IslandLogic.mascotTouchLeftFraction(
                IslandLogic.MASCOT_CAT,
            ) == 0.2f,
        )
        assertTrue(
            IslandLogic.mascotTouchTopFraction(
                IslandLogic.MASCOT_CAT,
            ) == 0.27f,
        )
    }

    @Test
    fun watchdogDelayTiers() {
        // 当前条/预览最快，音乐次之，只有充电最慢，闲置自停
        assertEquals(
            1_000L,
            IslandLogic.watchdogDelayMs(
                hasCurrentOrPreview = true, hasMusic = true,
                hasCharging = true,
            ),
        )
        assertEquals(
            5_000L,
            IslandLogic.watchdogDelayMs(
                hasCurrentOrPreview = false, hasMusic = true,
                hasCharging = true,
            ),
        )
        assertEquals(
            15_000L,
            IslandLogic.watchdogDelayMs(
                hasCurrentOrPreview = false, hasMusic = false,
                hasCharging = true,
            ),
        )
        // 什么都不在：看门狗不排，不唤醒对账
        assertNull(
            IslandLogic.watchdogDelayMs(
                hasCurrentOrPreview = false, hasMusic = false,
                hasCharging = false,
            ),
        )
        // 纯闲置形象：慢档 15 秒对账，被摘后靠它重画，
        // 窗口可见也不走 1 秒孤儿快档
        assertEquals(
            15_000L,
            IslandLogic.watchdogDelayMs(
                hasCurrentOrPreview = false, hasMusic = false,
                hasCharging = false, hasIdleMascot = true,
            ),
        )
        assertEquals(
            15_000L,
            IslandLogic.watchdogDelayMs(
                hasCurrentOrPreview = false, hasMusic = false,
                hasCharging = false, hasVisibleWindow = true,
                hasIdleMascot = true,
            ),
        )
    }

    @Test
    fun retainKeysProtectsJustArrived() {
        val s = IslandLogic.State()
        s.offer(event("old", at = 1000), 1000)
        s.offer(event("fresh", at = 9000), 9000)
        // 快照在 8000 拍的：fresh 不在名单里也不能误杀，
        // old 不在名单且不新鲜才删。
        val protected = s.recentKeysSince(8000 - 10_000L)
        assertTrue("fresh" in protected)
        assertEquals(
            IslandLogic.RemoveResult.CURRENT,
            s.retainKeys(emptySet(), 9500, protectedKeys = setOf("fresh")),
        )
        assertEquals("fresh", s.current?.key)
    }

    @Test
    fun callUpdateRenewsCapAndBody() {
        val s = IslandLogic.State()
        s.offer(
            event("call", IslandLogic.Kind.CALL, body = "00:01", at = 0),
            0,
        )
        // 9 分钟时通话计时更新：正文刷新、10 分钟上限重算，
        // 长通话到 10 分钟不消失。
        val changed = s.updateCall(
            event(
                "call", IslandLogic.Kind.CALL, body = "09:00",
                at = 540_000,
            ),
            540_000,
        )
        assertTrue(changed)
        assertEquals("09:00", s.current?.body)
        assertFalse(s.isCurrentExpired(600_000))
        assertTrue(
            s.isCurrentExpired(540_000 + IslandLogic.CALL_MAX_CURRENT_MS),
        )
        // 内容没变不要求重画，但对账确认还在通话照样续命：
        // 拨号器正文恒为「通话中」不带计时时，长通话靠
        // 活跃对账续命，10 分钟不消失（复现：旧逻辑只在
        // 内容变化时续命，不变正文到点必消失）。
        assertFalse(
            s.updateCall(
                event(
                    "call", IslandLogic.Kind.CALL, body = "09:00",
                    at = 600_000,
                ),
                600_000,
            ),
        )
        assertFalse(
            s.isCurrentExpired(540_000 + IslandLogic.CALL_MAX_CURRENT_MS),
        )
        assertTrue(
            s.isCurrentExpired(600_000 + IslandLogic.CALL_MAX_CURRENT_MS),
        )
        assertFalse(
            s.updateCall(
                event("other", IslandLogic.Kind.CALL, at = 0), 0,
            ),
        )
    }

    @Test
    fun mediaThrottleAndWindowRetryAndAlbumClear() {
        assertTrue(IslandLogic.mediaSessionsDue(0L, 100L))
        assertFalse(IslandLogic.mediaSessionsDue(1000L, 1500L))
        assertTrue(IslandLogic.mediaSessionsDue(1000L, 1800L))
        assertEquals(2_000L, IslandLogic.windowRetryDelayMs(0))
        assertEquals(5_000L, IslandLogic.windowRetryDelayMs(1))
        assertEquals(60_000L, IslandLogic.windowRetryDelayMs(99))
        assertTrue(IslandLogic.windowRetryAllowed(9))
        assertFalse(IslandLogic.windowRetryAllowed(10))
        // 无封面新歌清旧图；同歌没封面不清；有封面不清。
        assertTrue(IslandLogic.shouldClearAlbum("music:a", "music:b", true))
        assertFalse(IslandLogic.shouldClearAlbum("music:a", "music:a", true))
        assertFalse(IslandLogic.shouldClearAlbum("music:a", "music:b", false))
        assertFalse(IslandLogic.shouldClearAlbum(null, "music:b", true))
    }

    @Test
    fun watchdogVisibleWindowDoesNotStop() {
        // 状态空但窗口可见（孤儿冻结帧）：看门狗不自停。
        assertEquals(
            1_000L,
            IslandLogic.watchdogDelayMs(
                hasCurrentOrPreview = false, hasMusic = false,
                hasCharging = false, hasVisibleWindow = true,
            ),
        )
    }

    @Test
    fun watchdogCallOnlyTier() {
        assertEquals(
            15_000L,
            IslandLogic.watchdogDelayMs(
                hasCurrentOrPreview = false, hasMusic = false,
                hasCharging = false, hasCallOnly = true,
            ),
        )
    }

    @Test
    fun windowUsableFailedStatusVetoesPermission() {
        fun usable(
            overlay: Boolean,
            a11yOverlay: Boolean = false,
            a11yRunning: Boolean = false,
            status: IslandLogic.WindowStatus,
        ) = IslandLogic.windowUsable(overlay, a11yOverlay, a11yRunning, status)

        // 还没建过窗有权限算可用；建窗失败一票否决，
        // 普通窗 addView 失败后有授权也不假报可用。
        assertTrue(usable(true, status = IslandLogic.WindowStatus.UNKNOWN))
        assertFalse(
            usable(true, status = IslandLogic.WindowStatus.FAILED_NO_PERMISSION),
        )
        assertTrue(usable(true, status = IslandLogic.WindowStatus.ORDINARY))
        assertTrue(
            usable(true, status = IslandLogic.WindowStatus.FALLBACK_ORDINARY),
        )
        // 无障碍层路：开关开且在跑才算，失败态同样否决。
        assertTrue(
            usable(
                false, a11yOverlay = true, a11yRunning = true,
                status = IslandLogic.WindowStatus.A11Y,
            ),
        )
        assertFalse(
            usable(
                false, a11yOverlay = true, a11yRunning = true,
                status = IslandLogic.WindowStatus.FAILED_NO_PERMISSION,
            ),
        )
        assertFalse(
            usable(
                false, a11yOverlay = true, a11yRunning = false,
                status = IslandLogic.WindowStatus.UNKNOWN,
            ),
        )
        assertFalse(usable(false, status = IslandLogic.WindowStatus.UNKNOWN))
    }

    @Test
    fun watchdogWindowActionDetachedAndPreview() {
        fun action(
            preview: Boolean = false,
            showing: Boolean = false,
            mascot: Boolean = false,
            visible: Boolean = true,
            attached: Boolean = true,
            pending: Boolean = false,
            suppressed: Boolean = false,
            canShow: Boolean = true,
        ) = IslandLogic.watchdogWindowAction(
            hasPreview = preview,
            hasShowing = showing,
            idleMascotWanted = mascot,
            windowVisible = visible,
            windowAttached = attached,
            pendingAttach = pending,
            suppressed = suppressed,
            canShow = canShow,
        )

        // 当前条在、窗口真显示：不动。
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(showing = true),
        )
        // detached 但仍 VISIBLE：旧只查 visibility 会漏，
        // 现在重画当前条。
        assertEquals(
            IslandLogic.WatchdogWindowAction.RENDER_SHOWING,
            action(showing = true, attached = false),
        )
        // 刚 addView 附着待定期豁免：不误判 detached 重建。
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(showing = true, attached = false, pending = true),
        )
        // 窗口不可见照旧重画；被抑制/没权限不重画。
        assertEquals(
            IslandLogic.WatchdogWindowAction.RENDER_SHOWING,
            action(showing = true, visible = false, attached = false),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(showing = true, attached = false, suppressed = true),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(showing = true, attached = false, canShow = false),
        )
        // 预览同口径：detached 重画预览，优先于当前条；
        // 附着待定期同样豁免。
        assertEquals(
            IslandLogic.WatchdogWindowAction.RENDER_PREVIEW,
            action(preview = true, showing = true, attached = false),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(preview = true, attached = false, pending = true),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(preview = true),
        )
        // 什么内容都没有窗口还可见：收掉孤儿冻结帧；
        // 闲置形象要显示且窗口真显示时不动。
        assertEquals(
            IslandLogic.WatchdogWindowAction.HIDE,
            action(),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(mascot = true),
        )
        // 闲置形象 detached 但仍 VISIBLE：重画形象，不只
        // 做到不收掉；附着待定期豁免；被抑制/没权限不重画。
        assertEquals(
            IslandLogic.WatchdogWindowAction.RENDER_IDLE,
            action(mascot = true, attached = false),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.RENDER_IDLE,
            action(mascot = true, visible = false, attached = false),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(mascot = true, attached = false, pending = true),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(mascot = true, attached = false, suppressed = true),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(mascot = true, attached = false, canShow = false),
        )
        assertEquals(
            IslandLogic.WatchdogWindowAction.NONE,
            action(visible = false, attached = false),
        )
    }

    @Test
    fun insetsFailureLogRateLimited() {
        // 首次记，60 秒内不重复记，满 60 秒再记；
        // 时钟回拨不记。
        assertTrue(IslandLogic.insetsFailureLogDue(0L, 1_000L))
        assertFalse(IslandLogic.insetsFailureLogDue(1_000L, 2_000L))
        assertFalse(IslandLogic.insetsFailureLogDue(1_000L, 60_999L))
        assertTrue(IslandLogic.insetsFailureLogDue(1_000L, 61_000L))
        assertFalse(IslandLogic.insetsFailureLogDue(61_000L, 1_000L))
    }

    @Test
    fun swallowedFailureLogRateLimited() {
        // 同位置首次记，60 秒内不重复，满 60 秒再记；
        // 时钟回拨不记。
        assertTrue(IslandLogic.swallowedFailureLogDue(0L, 1_000L))
        assertFalse(IslandLogic.swallowedFailureLogDue(1_000L, 2_000L))
        assertFalse(
            IslandLogic.swallowedFailureLogDue(1_000L, 60_999L),
        )
        assertTrue(IslandLogic.swallowedFailureLogDue(1_000L, 61_000L))
        assertFalse(IslandLogic.swallowedFailureLogDue(61_000L, 1_000L))
    }

    @Test
    fun callDndRecordRealSbnKeyRoundTrip() {
        // Real sbn.key carries pipes: 0|package|1|null|uid.
        // The old key|postTime|blocked format split into 7
        // parts and never read back.
        val key = "0|com.android.incallui|1|null|10123"
        val now = 1_800_000_000_000L
        val stored = mergeCallDndDecisions(
            "", key, now, blocked = true, now = now,
        )
        assertEquals(true, findCallDndDecision(stored, key, now))
        // First sight wins: a call update with a different
        // postTime and flipped DND must not overwrite.
        val updated = mergeCallDndDecisions(
            stored, key, now + 30_000L,
            blocked = false, now = now + 30_000L,
        )
        assertEquals(true, findCallDndDecision(updated, key, now + 30_000L))
        // Hangup cleanup: next call with the same key is
        // judged fresh.
        val cleared = removeCallDndDecision(updated, key)
        assertNull(findCallDndDecision(cleared, key, now + 30_000L))
        val next = mergeCallDndDecisions(
            cleared, key, now + 60_000L,
            blocked = false, now = now + 60_000L,
        )
        assertEquals(false, findCallDndDecision(next, key, now + 60_000L))
        // Encode/decode round trip with the real key shape.
        val record = CallDndRecord(key, now, blocked = true)
        assertEquals(record, decodeCallDndRecord(
            encodeCallDndRecord(record),
        ))
        // Old-format and garbage lines read as absent, not crash.
        assertNull(findCallDndDecision("$key|$now|1", key, now))
        assertNull(findCallDndDecision("garbage", key, now))
        // Cap keeps the newest, not the oldest.
        var many = ""
        for (i in 0 until 25) {
            many = mergeCallDndDecisions(
                many, "0|pkg$i|1|null|10123",
                now + i, blocked = i % 2 == 0, now = now + i,
            )
        }
        assertNull(findCallDndDecision(many, "0|pkg0|1|null|10123", now + 24))
        assertEquals(
            true,
            findCallDndDecision(many, "0|pkg24|1|null|10123", now + 24),
        )
        assertEquals(20, many.lines().size)
        // Lookup itself judges expiry: a record whose hangup
        // cleanup was missed must not govern the next call
        // with the same key an hour later.
        assertEquals(
            true,
            findCallDndDecision(
                stored, key, now + 3_599_999L,
            ),
        )
        assertNull(
            findCallDndDecision(
                stored, key, now + 3_600_000L,
            ),
        )
        assertNull(
            findCallDndDecision(
                stored, key, now + 7_200_000L,
            ),
        )
        // 通话更新续期：判定不变，时刻续到更新时，
        // 长通话超一小时不翻案。
        val renewed = mergeCallDndDecisions(
            stored, key, now, blocked = false,
            now = now + 3_500_000L,
        )
        assertEquals(
            true,
            findCallDndDecision(renewed, key, now + 7_000_000L),
        )
        // 迟到首见：postTime 很旧也按首见时刻算，不一写就过期。
        val late = mergeCallDndDecisions(
            "", key, now - 7_200_000L, blocked = true, now = now,
        )
        assertEquals(true, findCallDndDecision(late, key, now + 60_000L))
    }

    @Test
    fun lateChildDropsQueuedSameGroupSummaryToo() {
        fun ev(
            key: String, summary: Boolean, at: Long,
            group: String = "g1", pkg: String = "pkg.chat",
        ) = IslandLogic.Event(
            key, pkg, "chat", "t", "b", false,
            IslandLogic.Kind.NOTIFICATION, at,
            groupKey = group, isGroupSummary = summary,
        )
        // Current summary + queued same-group summary: the
        // child replaces the current one and the queued old
        // summary must not pop afterwards.
        val s = IslandLogic.State()
        s.offer(ev("other", false, 0, group = "g9"), 0)
        s.offer(ev("sum1", true, 100), 100)
        s.offer(ev("sum2", true, 200), 200)
        // Promote sum1 to current by dismissing other.
        s.dismissCurrent(300)
        assertEquals("sum1", s.showing?.key)
        assertTrue(immediate(s.offer(ev("child", false, 400), 400)))
        assertEquals("child", s.showing?.key)
        assertEquals(0, s.queuedCount)
        // Neither summary resurrects on repost.
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(ev("sum2", true, 500), 500),
        )
    }

    @Test
    fun callReconnectAfterDisconnectReshows() {
        // 通话岛重连消失复现：断开清理给当前来电记抑制，
        // 重连回放 offer 被挡死。修后断开不清手动抑制、
        // 也不给正通话来电记抑制，回放照常上岛。
        val s = IslandLogic.State()
        s.offer(event("call", IslandLogic.Kind.CALL, at = 1000), 1000)
        s.offer(event("a", at = 1000), 1000)
        s.clearTransientForDisconnect(2000)
        assertNull(s.showing)
        assertTrue(
            immediate(
                s.offer(event("call", IslandLogic.Kind.CALL, at = 3000), 3000),
            ),
        )
        // 普通条断开后 repost 仍去重不重复弹。
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(event("a", at = 3000), 3000),
        )
        // 手动收起的来电断开重连也不复活。
        val s2 = IslandLogic.State()
        s2.offer(event("call", IslandLogic.Kind.CALL, at = 1000), 1000)
        s2.dismissCurrent(2000)
        s2.clearTransientForDisconnect(3000)
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s2.offer(event("call", IslandLogic.Kind.CALL, at = 4000), 4000),
        )
    }

    @Test
    fun suppressionPauseFreezesQueueAndCurrent() {
        // 锁屏/横屏/全屏队列烧完复现：抑制期间当前条计时
        // 与排队 TTL 冻结，恢复后剩余时长原样保留。
        val s = IslandLogic.State()
        s.offer(event("a", at = 0), 0)
        s.offer(event("b", at = 1000), 1000)
        assertTrue(s.setPaused(true, 2000))
        assertFalse(s.setPaused(true, 3000))
        assertFalse(s.pruneQueue(100_000))
        assertFalse(s.isCurrentExpired(100_000))
        assertNull(s.nextQueueExpiryAt())
        // 抑制期间新到的也排队冻结，不烧 TTL。
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s.offer(event("c", at = 50_000), 50_000),
        )
        assertTrue(s.setPaused(false, 62_000))
        // a 原截止 4500 平移 60 秒，恢复时还剩 2.5 秒。
        assertEquals(2500L, s.dismissDelayMs(62_000))
        // b 排队过期时刻同样平移，不一恢复就被清掉。
        assertEquals(91_000L, s.nextQueueExpiryAt())
        assertEquals(listOf("b", "c"), s.queuedKeys())
        assertEquals("b", s.dismissCurrent(62_000)?.key)
        assertEquals(4500L, s.dismissDelayMs(62_000))
        // 来电不冻结：暂停期间照常按硬上限到期兜底。
        val s2 = IslandLogic.State()
        s2.offer(event("call", IslandLogic.Kind.CALL, at = 0), 0)
        s2.setPaused(true, 1000)
        assertTrue(s2.isCurrentExpired(IslandLogic.CALL_MAX_CURRENT_MS))
    }

    @Test
    fun longPauseDropsQueuedOldNotifications() {
        // 锁屏久了解锁：旧通知不补弹，来电保留。
        val s = IslandLogic.State()
        s.offer(event("a", at = 0), 0)
        s.offer(event("b", at = 1000), 1000)
        s.setPaused(true, 2000)
        assertTrue(s.setPaused(false, 2000 + 121_000))
        assertEquals(null, s.current)
        assertEquals(emptyList<String>(), s.queuedKeys())
        val s2 = IslandLogic.State()
        s2.offer(event("call", IslandLogic.Kind.CALL, at = 0), 0)
        s2.setPaused(true, 1000)
        s2.setPaused(false, 1000 + 121_000)
        assertEquals("call", s2.current?.key)
    }

    @Test
    fun smsDualPackageDedupOnIsland() {
        fun sms(key: String, pkg: String, at: Long, title: String = "10086") =
            IslandLogic.Event(
                key, pkg, "短信", title, "验证码 123456", false,
                IslandLogic.Kind.NOTIFICATION, at,
            )
        val s = IslandLogic.State()
        // 默认短信应用先到上岛，系统组件同文第二条丢掉。
        assertTrue(immediate(s.offer(sms("k1", "com.example.sms", 1000), 1000)))
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s.offer(sms("k2", IslandLogic.SMS_SERVICE_PACKAGE, 2000), 2000),
        )
        assertEquals(0, s.queuedCount)
        // 同包真第二条同文照常排队，不误拦。
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s.offer(sms("k3", "com.example.sms", 3000), 3000),
        )
        // 第一条已收起记已见，第二包迟到仍认出丢掉；
        // 超过去重窗的同文是新短信照常弹。
        val s2 = IslandLogic.State()
        s2.offer(sms("k1", IslandLogic.SMS_SERVICE_PACKAGE, 1000), 1000)
        s2.dismissCurrent(2000)
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s2.offer(sms("k2", "com.example.sms", 5000), 5000),
        )
        assertTrue(
            immediate(s2.offer(sms("k2", "com.example.sms", 40_000), 40_000)),
        )
        // 一边标题空白也算同一条；两个普通应用同文不拦。
        assertTrue(
            IslandLogic.isSmsDualPackageDuplicate(
                sms("x", "com.example.sms", 1000, title = ""),
                sms("y", IslandLogic.SMS_SERVICE_PACKAGE, 1500),
            ),
        )
        assertFalse(
            IslandLogic.isSmsDualPackageDuplicate(
                sms("x", "com.example.a", 1000),
                sms("y", "com.example.b", 1500),
            ),
        )
    }

    @Test
    fun chargingTransientNeverOutranksRealNotifications() {
        // 充电越级：弹一下排在真实通知之后，后到的真实
        // 通知插到它前面；正显示时真实通知直接抢占。
        val s = IslandLogic.State()
        s.offer(event("a", at = 0), 0)
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s.offer(event("charging-transient", at = 100), 100),
        )
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s.offer(event("b", at = 200), 200),
        )
        assertEquals(listOf("b", "charging-transient"), s.queuedKeys())
        assertEquals("b", s.dismissCurrent(300)?.key)

        val s2 = IslandLogic.State()
        s2.offer(event("charging-transient", at = 0), 0)
        assertTrue(immediate(s2.offer(event("a", at = 100), 100)))
        assertEquals("a", s2.current?.key)
        assertEquals(0, s2.queuedCount)

        // 队列满真实条时充电弹一下自己丢，不挤真实条；
        // 新真实条进满队先淘汰排队的充电弹一下。
        val s3 = IslandLogic.State()
        s3.offer(event("cur", at = 0), 0)
        repeat(IslandLogic.MAX_QUEUE) { i ->
            s3.offer(event("q$i", at = 100L + i), 100L + i)
        }
        assertEquals(
            IslandLogic.OfferResult.DROPPED,
            s3.offer(event("charging-transient", at = 500), 500),
        )
        assertEquals(IslandLogic.MAX_QUEUE, s3.queuedCount)

        val s4 = IslandLogic.State()
        s4.offer(event("cur", at = 0), 0)
        s4.offer(event("charging-transient", at = 100), 100)
        repeat(IslandLogic.MAX_QUEUE - 1) { i ->
            s4.offer(event("q$i", at = 200L + i), 200L + i)
        }
        assertEquals(
            IslandLogic.OfferResult.QUEUED,
            s4.offer(event("fresh", at = 500), 500),
        )
        assertFalse("charging-transient" in s4.queuedKeys())
        assertTrue("fresh" in s4.queuedKeys())
    }

    @Test
    fun musicTransientTimeoutWindowRetryCooldownAndWaveTruth() {
        // 音乐缓冲常驻：过渡态超 30 秒收常驻判定。
        assertFalse(IslandLogic.musicTransientExpired(0L, 100_000L))
        assertFalse(IslandLogic.musicTransientExpired(1000L, 30_999L))
        assertTrue(IslandLogic.musicTransientExpired(1000L, 31_000L))
        // 建窗重试耗尽：冷却满才重置重新一轮。
        assertFalse(
            IslandLogic.windowRetryResetDue(
                IslandLogic.MAX_WINDOW_RETRY_ATTEMPTS, 1000L, 60_999L,
            ),
        )
        assertTrue(
            IslandLogic.windowRetryResetDue(
                IslandLogic.MAX_WINDOW_RETRY_ATTEMPTS, 1000L, 61_000L,
            ),
        )
        assertFalse(IslandLogic.windowRetryResetDue(3, 1000L, 1_000_000L))
        // 声波预测不冒充真出声：预测念但没出声不跳，
        // 真出声/听歌/试弹才跳。
        assertFalse(
            IslandLogic.waveAnimationAllowed(
                willSpeak = true, isMusic = false,
                isPreview = false, actuallySpeaking = false,
            ),
        )
        assertTrue(
            IslandLogic.waveAnimationAllowed(
                willSpeak = true, isMusic = false,
                isPreview = false, actuallySpeaking = true,
            ),
        )
        assertTrue(
            IslandLogic.waveAnimationAllowed(
                willSpeak = false, isMusic = true,
                isPreview = false, actuallySpeaking = false,
            ),
        )
        assertFalse(
            IslandLogic.waveAnimationAllowed(
                willSpeak = false, isMusic = false,
                isPreview = false, actuallySpeaking = true,
            ),
        )
        // 状态图标自绘口径：充电电池、其余无（不挂静音误导）。
        assertEquals(
            IslandLogic.StatusIcon.BATTERY,
            IslandLogic.statusIcon(
                true, IslandLogic.Kind.NOTIFICATION, false,
            ),
        )
        assertEquals(
            IslandLogic.StatusIcon.NONE,
            IslandLogic.statusIcon(
                false, IslandLogic.Kind.NOTIFICATION, false,
            ),
        )
        assertEquals(
            IslandLogic.StatusIcon.NONE,
            IslandLogic.statusIcon(
                false, IslandLogic.Kind.NOTIFICATION, true,
            ),
        )
        assertEquals(
            IslandLogic.StatusIcon.NONE,
            IslandLogic.statusIcon(false, IslandLogic.Kind.CALL, false),
        )
        // 形象动画开关提示口径。
        assertEquals(
            IslandLogic.MascotAnimationHint.NEED_MASCOT,
            IslandLogic.mascotAnimationHint(
                IslandLogic.MASCOT_OFF, islandEnabled = true,
            ),
        )
        assertEquals(
            IslandLogic.MascotAnimationHint.NEED_ISLAND,
            IslandLogic.mascotAnimationHint(
                IslandLogic.MASCOT_BOY, islandEnabled = false,
            ),
        )
        assertEquals(
            IslandLogic.MascotAnimationHint.NONE,
            IslandLogic.mascotAnimationHint(
                IslandLogic.MASCOT_BOY, islandEnabled = true,
            ),
        )
        // 子真弹登记时机：排队/抑制/预览占屏都不登记。
        assertTrue(
            IslandLogic.shouldFireShownCallback(
                isCurrent = true, previewShowing = false,
                rootVisible = true, attachedOrPending = true,
                suppressed = false,
            ),
        )
        assertFalse(
            IslandLogic.shouldFireShownCallback(
                isCurrent = false, previewShowing = false,
                rootVisible = true, attachedOrPending = true,
                suppressed = false,
            ),
        )
        assertFalse(
            IslandLogic.shouldFireShownCallback(
                isCurrent = true, previewShowing = false,
                rootVisible = true, attachedOrPending = true,
                suppressed = true,
            ),
        )
        assertFalse(
            IslandLogic.shouldFireShownCallback(
                isCurrent = true, previewShowing = true,
                rootVisible = true, attachedOrPending = true,
                suppressed = false,
            ),
        )
        // 窗口没真附着（刚 addView 待 traversal 也算没附着，
        // 控制器只传 isAttachedToWindow）不报真弹，
        // 等真附着那一刻再判定。
        assertFalse(
            IslandLogic.shouldFireShownCallback(
                isCurrent = true, previewShowing = false,
                rootVisible = true, attachedOrPending = false,
                suppressed = false,
            ),
        )
        // 排队中的同 key 来电更新也不是真露面。
        assertFalse(
            IslandLogic.shouldFireShownCallback(
                isCurrent = false, previewShowing = false,
                rootVisible = true, attachedOrPending = false,
                suppressed = false,
            ),
        )
    }

    @Test
    fun pendingAttachListenerGateDeduplicates() {
        val gate = PendingAttachListenerGate()
        val rootA = Any()
        val rootB = Any()
        // 同窗口同条反复判定只挂一次。
        assertTrue(gate.shouldRegister(rootA, "k1"))
        assertFalse(gate.shouldRegister(rootA, "k1"))
        assertFalse(gate.shouldRegister(rootA, "k1"))
        // 换条或换窗放行重新挂（控制器先摘旧监听）。
        assertTrue(gate.shouldRegister(rootA, "k2"))
        assertFalse(gate.shouldRegister(rootA, "k2"))
        assertTrue(gate.shouldRegister(rootB, "k2"))
        // 旧监听迟到 clear 不清掉当前记录。
        gate.clear(rootA, "k2")
        assertFalse(gate.shouldRegister(rootB, "k2"))
        // 当前监听触发后 clear，下一次可再挂。
        gate.clear(rootB, "k2")
        assertTrue(gate.shouldRegister(rootB, "k2"))
    }


    @Test
    fun pendingOutcomeOrphanPrunedAtRemovalPoint() {
        val tracker = IslandLogic.PendingOutcomeTracker()
        tracker.acquire("orphan", 0L)
        val queuedFirst = tracker.acquire("queued", 0L)
        tracker.acquire("fresh", 59_000L)
        assertTrue(tracker.has("orphan"))
        // Aged + not kept: pruned, so placeholder expiry is
        // no longer defeated forever. Kept (queued) and
        // young (in-flight) entries survive.
        val pruned = tracker.pruneOrphans(
            keep = setOf("queued"),
            nowMs = 61_000L,
            graceMs = 60_000L,
        )
        assertEquals(listOf("orphan"), pruned)
        assertFalse(tracker.has("orphan"))
        assertTrue(tracker.has("queued"))
        assertTrue(tracker.has("fresh"))
        // Counts: two acquires need two releases, each
        // bound to its own token.
        val queuedSecond = tracker.acquire("queued", 62_000L)
        tracker.release("queued", queuedFirst)
        assertTrue(tracker.has("queued"))
        tracker.release("queued", queuedSecond)
        assertFalse(tracker.has("queued"))
        // Release of an unknown key is a no-op.
        tracker.release("nope", queuedFirst)
        assertFalse(tracker.has("nope"))
    }

    @Test
    fun pendingOutcomeReacquireSurvivesOrphanPrune() {
        val tracker = IslandLogic.PendingOutcomeTracker()
        tracker.acquire("k", 0L)
        // Same key acquired again recently: the live count
        // must not be pruned under the old first timestamp.
        val recent = tracker.acquire("k", 61_000L)
        val pruned = tracker.pruneOrphans(
            keep = emptySet(),
            nowMs = 61_000L,
            graceMs = 60_000L,
        )
        assertEquals(emptyList<String>(), pruned)
        assertTrue(tracker.has("k"))
        // Only the recent acquire remains.
        tracker.release("k", recent)
        assertFalse(tracker.has("k"))
    }

    @Test
    fun pendingOutcomeTrackerIsCapped() {
        val tracker = IslandLogic.PendingOutcomeTracker(cap = 3)
        tracker.acquire("a", 0L)
        tracker.acquire("b", 1L)
        tracker.acquire("c", 2L)
        tracker.acquire("d", 3L)
        // Oldest evicted past the cap, never unbounded.
        assertFalse(tracker.has("a"))
        assertTrue(tracker.has("b"))
        assertTrue(tracker.has("d"))
    }

    @Test
    fun pendingOutcomeLateReleaseCannotDeductNewCount() {
        val tracker = IslandLogic.PendingOutcomeTracker()
        // First acquire is pruned as an orphan; the same key
        // is then acquired again by a newer forward.
        val stale = tracker.acquire("k", 0L)
        tracker.pruneOrphans(
            keep = emptySet(), nowMs = 61_000L, graceMs = 60_000L,
        )
        assertFalse(tracker.has("k"))
        val fresh = tracker.acquire("k", 62_000L)
        // The first outcome's late callback releases its own
        // token: the new count must survive.
        tracker.release("k", stale)
        assertTrue(tracker.has("k"))
        // Releasing the same token twice deducts once.
        tracker.release("k", fresh)
        assertFalse(tracker.has("k"))
        val again = tracker.acquire("k", 63_000L)
        tracker.release("k", fresh)
        assertTrue(tracker.has("k"))
        tracker.release("k", again)
        assertFalse(tracker.has("k"))
    }

}
