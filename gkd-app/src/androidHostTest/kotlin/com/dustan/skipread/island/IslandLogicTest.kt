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
    ) = IslandLogic.Event(key, "pkg.$key", key, "t", "b", willSpeak, kind)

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
        // 来电即使常驻也弹
        assertTrue(show(ongoing = true, category = "call"))
    }

    @Test
    fun queueAndBubbleCount() {
        val s = IslandLogic.State()
        assertTrue(s.offer(event("a")))
        assertFalse(s.offer(event("b")))
        assertFalse(s.offer(event("c")))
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
        assertFalse(s.offer(event("b")))
        assertEquals(1, s.queuedCount)
        assertTrue(s.offer(event("a")))
        assertEquals(1, s.queuedCount)
    }

    @Test
    fun callPreemptsNotificationAndMusicIsBase() {
        val s = IslandLogic.State()
        assertTrue(s.offer(event("music", IslandLogic.Kind.MUSIC)))
        assertEquals("music", s.showing?.key)
        assertTrue(s.offer(event("a")))
        assertEquals("a", s.showing?.key)
        assertTrue(s.offer(event("call", IslandLogic.Kind.CALL)))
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
        assertTrue(s.offer(event("charging", IslandLogic.Kind.CHARGING)))
        assertEquals("charging", s.showing?.key)
        // 通知盖过充电常驻，完了回充电
        assertTrue(s.offer(event("a")))
        assertEquals("a", s.showing?.key)
        assertEquals("charging", s.dismissCurrent()?.key)
        // 听歌盖过充电，暂停后回充电
        assertTrue(s.offer(event("music:x", IslandLogic.Kind.MUSIC)))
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
        assertFalse(s.offer(event("charging", IslandLogic.Kind.CHARGING)))
        assertNull(s.showing)
        s.clearCharging()
        assertTrue(s.offer(event("charging", IslandLogic.Kind.CHARGING)))

        val m = IslandLogic.State()
        m.offer(event("music:song1", IslandLogic.Kind.MUSIC))
        assertNull(m.dismissResident())
        assertFalse(m.offer(event("music:song1", IslandLogic.Kind.MUSIC)))
        // 下一首 key 变了再显示
        assertTrue(m.offer(event("music:song2", IslandLogic.Kind.MUSIC)))
        // 暂停再播：clearMusic 清抑制
        m.dismissResident()
        m.clearMusic()
        assertTrue(m.offer(event("music:song2", IslandLogic.Kind.MUSIC)))
    }

    @Test
    fun sizeScaleLevels() {
        assertTrue(IslandLogic.sizeScale(0) == 1f)
        assertTrue(IslandLogic.sizeScale(1) > 1f)
        assertTrue(IslandLogic.sizeScale(2) > IslandLogic.sizeScale(1))
        assertTrue(IslandLogic.sizeScale(99) == 1f)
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
