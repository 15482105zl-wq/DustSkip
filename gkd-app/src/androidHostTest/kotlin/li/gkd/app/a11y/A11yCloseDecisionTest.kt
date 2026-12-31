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
