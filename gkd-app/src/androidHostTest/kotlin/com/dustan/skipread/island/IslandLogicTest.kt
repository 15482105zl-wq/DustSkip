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
    ) = IslandLogic.Event(key, "pkg.$key", key, title, body, willSpeak, kind)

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
        ) = IslandLogic.shouldShow(ongoing, summary, progress, category, own, content)

        assertTrue(show())
        assertFalse(show(ongoing = true)) // 音乐条/保活常驻
        assertFalse(show(summary = true))
        assertFalse(show(progress = true)) // 下载进度
        assertFalse(show(category = "transport"))
        assertFalse(show(own = true))
        assertFalse(show(content = false))
        // 来电第一次响铃（非 ongoing）弹；ongoing 来电是通话中更新，不重弹
        assertTrue(show(category = "call"))
        assertFalse(show(ongoing = true, category = "call"))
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
}
