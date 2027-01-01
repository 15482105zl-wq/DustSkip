package li.gkd.app.ui.home

import kotlin.test.Test
import kotlin.test.assertEquals

class SkipAdsPermissionRemainingTest {
    @Test
    fun automationModeCountsPrivilegeNotOnlyBattery() {
        // 新装默认自动化：特权没连、电池已放行，仍差 1 项，
        // 不能报全部就绪。
        assertEquals(
            1,
            skipAdsPermissionRemaining(
                useA11y = false,
                a11yEnabled = false,
                privilegeReady = false,
                batteryUnrestricted = true,
            ),
        )
        // 特权连上且电池放行才算齐。
        assertEquals(
            0,
            skipAdsPermissionRemaining(
                useA11y = false,
                a11yEnabled = false,
                privilegeReady = true,
                batteryUnrestricted = true,
            ),
        )
        // 自动化模式不数主无障碍：无障碍开着也替不了特权。
        assertEquals(
            1,
            skipAdsPermissionRemaining(
                useA11y = false,
                a11yEnabled = true,
                privilegeReady = false,
                batteryUnrestricted = true,
            ),
        )
    }

    @Test
    fun a11yModeCountsA11yAndBattery() {
        assertEquals(
            2,
            skipAdsPermissionRemaining(
                useA11y = true,
                a11yEnabled = false,
                privilegeReady = true,
                batteryUnrestricted = false,
            ),
        )
        assertEquals(
            0,
            skipAdsPermissionRemaining(
                useA11y = true,
                a11yEnabled = true,
                privilegeReady = false,
                batteryUnrestricted = true,
            ),
        )
        // 电池状态还没回来不计入，避免首帧误报。
        assertEquals(
            0,
            skipAdsPermissionRemaining(
                useA11y = true,
                a11yEnabled = true,
                privilegeReady = false,
                batteryUnrestricted = null,
            ),
        )
    }
}
