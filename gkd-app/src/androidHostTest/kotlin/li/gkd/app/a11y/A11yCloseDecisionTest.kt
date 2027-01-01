package li.gkd.app.a11y

import org.junit.Assert.assertEquals
import org.junit.Test

class A11yCloseDecisionTest {
    private val own = "com.dustan.skipread"
    private val now = 1_000_000L

    @Test
    fun writerIsSettingsIsUserClosed() {
        assertEquals(
            A11yCloseDecision.UserClosed,
            decideA11yClose("com.android.settings", own, now, 0L),
        )
    }

    @Test
    fun writerIsOwnPackageIsUserClosed() {
        assertEquals(
            A11yCloseDecision.UserClosed,
            decideA11yClose(own, own, now, 0L),
        )
    }

    @Test
    fun writerIsOtherPackageIsKilledBySystem() {
        assertEquals(
            A11yCloseDecision.KilledBySystem,
            decideA11yClose("com.vivo.safecenter", own, now, 0L),
        )
    }

    @Test
    fun unknownWriterFirstTimeIsUnknownFirst() {
        assertEquals(
            A11yCloseDecision.UnknownFirst,
            decideA11yClose(null, own, now, 0L),
        )
        // 距上一次外部关闭已满 10 分钟，同样按首次处理。
        assertEquals(
            A11yCloseDecision.UnknownFirst,
            decideA11yClose(null, own, now, now - 600_000L),
        )
    }

    @Test
    fun sentinelCountDoesNotGrowWithinSameKillEpisode() {
        // 用户自己关的清零，不留着误判下一次正常开关。
        assertEquals(
            0,
            a11ySentinelCountAfter(A11yCloseDecision.UserClosed, 3, true),
        )
        assertEquals(
            0L,
            a11ySentinelLastAtAfter(A11yCloseDecision.UserClosed, now),
        )
        // 读不到写入者的首次只记 1。
        assertEquals(
            1,
            a11ySentinelCountAfter(A11yCloseDecision.UnknownFirst, 0, false),
        )
        // 新一轮被清涨 1；同一轮还没稳定/重置，重复销毁不重复涨。
        assertEquals(
            1,
            a11ySentinelCountAfter(A11yCloseDecision.KilledBySystem, 0, false),
        )
        assertEquals(
            1,
            a11ySentinelCountAfter(A11yCloseDecision.KilledBySystem, 1, true),
        )
        assertEquals(
            now,
            a11ySentinelLastAtAfter(A11yCloseDecision.KilledBySystem, now),
        )
    }

    @Test
    fun unknownWriterSecondTimeWithin10MinIsKilledBySystem() {
        assertEquals(
            A11yCloseDecision.KilledBySystem,
            decideA11yClose(null, own, now, now - 599_999L),
        )
        // 旧 60 秒窗口外、10 分钟内也认被清（放宽）。
        assertEquals(
            A11yCloseDecision.KilledBySystem,
            decideA11yClose(null, own, now, now - 300_000L),
        )
    }
}
