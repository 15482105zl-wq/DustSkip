package li.gkd.app.ui.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import li.gkd.app.priv.PrivilegeCapabilities

class SkipAdsPermissionRemainingTest {
    @Test
    fun automationModeCountsPrivilegeNotOnlyBattery() {
        // 新装默认自动化：特权没连、电池已放行，仍差 1 项，
        // 不能报全部就绪。
        assertEquals(
            1,
            skipAdsPermissionRemaining(
                useA11y = false,
                a11yReady = false,
                privilegeReady = false,
                batteryUnrestricted = true,
            ),
        )
        // 特权连上且电池放行才算齐。
        assertEquals(
            0,
            skipAdsPermissionRemaining(
                useA11y = false,
                a11yReady = false,
                privilegeReady = true,
                batteryUnrestricted = true,
            ),
        )
        // 自动化模式不数主无障碍：无障碍开着也替不了特权。
        assertEquals(
            1,
            skipAdsPermissionRemaining(
                useA11y = false,
                a11yReady = true,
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
                a11yReady = false,
                privilegeReady = true,
                batteryUnrestricted = false,
            ),
        )
        assertEquals(
            0,
            skipAdsPermissionRemaining(
                useA11y = true,
                a11yReady = true,
                privilegeReady = false,
                batteryUnrestricted = true,
            ),
        )
        // 电池状态还没回来不计入，避免首帧误报。
        assertEquals(
            0,
            skipAdsPermissionRemaining(
                useA11y = true,
                a11yReady = true,
                privilegeReady = false,
                batteryUnrestricted = null,
            ),
        )
    }

    private fun platform(
        a11yRunning: Boolean = false,
        a11yEnabled: Boolean = false,
        privilegeAvailable: Boolean = true,
        capabilities: PrivilegeCapabilities? = null,
    ) = DashboardPlatformState(
        a11yRunning = a11yRunning,
        automationRunning = false,
        a11yEnabled = a11yEnabled,
        writeSecureSettings = true,
        partiallyDisabled = false,
        privilegeAvailable = privilegeAvailable,
        privilegeStatus = DashboardPrivilegeStatus.Connected,
        statusRunning = false,
        activityRunning = false,
        restricted = false,
        topAppId = "example.app",
        privilegeCapabilities = capabilities,
    )

    @Test
    fun privilegeReadyNeedsCapabilitiesReadBackUnrestricted() {
        val unrestricted = PrivilegeCapabilities(true, true, true, true)
        // 能力还没查回来（null）不是未受限：不能算就绪，
        // 否则首帧假就绪把首次引导永久消费。
        assertFalse(platform(capabilities = null).privilegeReady)
        // 查回且未受限才就绪。
        assertTrue(platform(capabilities = unrestricted).privilegeReady)
        // 查回但受限不就绪。
        assertFalse(
            platform(
                capabilities = unrestricted.copy(injectEvents = false),
            ).privilegeReady,
        )
        // 特权服务本身没连上，能力再全也不就绪。
        assertFalse(
            platform(
                privilegeAvailable = false,
                capabilities = unrestricted,
            ).privilegeReady,
        )
    }

    @Test
    fun a11yReadyNeedsServiceActuallyBound() {
        // 设置名单勾着但服务没绑定（被系统杀/还没连上）不算就绪。
        assertFalse(
            platform(a11yEnabled = true, a11yRunning = false).a11yReady,
        )
        // 服务真绑定运行才就绪。
        assertTrue(
            platform(a11yEnabled = true, a11yRunning = true).a11yReady,
        )
        assertFalse(platform().a11yReady)
        // 三处（自动引导/胶囊/引导页）共用同一计数：名单勾着
        // 未绑定时剩余不为 0，电池已放行也仍差无障碍 1 项。
        assertEquals(
            1,
            skipAdsPermissionRemaining(
                useA11y = true,
                a11yReady =
                    platform(a11yEnabled = true, a11yRunning = false)
                        .a11yReady,
                privilegeReady = false,
                batteryUnrestricted = true,
            ),
        )
    }

    @Test
    fun a11ySetupStateDistinguishesEnabledNotBound() {
        // 开关没开、服务没连：未开，教打开开关。
        assertEquals(
            A11ySetupState.NotEnabled,
            a11ySetupState(a11yEnabled = false, a11yReady = false),
        )
        // 开关已开但服务没绑定：故障态，换先关再开的文案，
        // 不能再教打开开关让用户来回循环。
        assertEquals(
            A11ySetupState.EnabledNotBound,
            a11ySetupState(a11yEnabled = true, a11yReady = false),
        )
        // 服务真绑定：已就绪。
        assertEquals(
            A11ySetupState.Ready,
            a11ySetupState(a11yEnabled = true, a11yReady = true),
        )
        // 真绑定是事实源：名单没勾但服务已连上也算就绪，
        // 不误报故障态。
        assertEquals(
            A11ySetupState.Ready,
            a11ySetupState(a11yEnabled = false, a11yReady = true),
        )
        // 故障态仍差 1 项（电池已放行），不报全部就绪。
        assertEquals(
            1,
            skipAdsPermissionRemaining(
                useA11y = true,
                a11yReady =
                    a11ySetupState(a11yEnabled = true, a11yReady = false) ==
                        A11ySetupState.Ready,
                privilegeReady = false,
                batteryUnrestricted = true,
            ),
        )
    }

    @Test
    fun setupGuideNotConsumedWhenConditionsAlreadyMet() {
        // 条件已齐：不打开，也不消费标记（None 不是消费），
        // 之后真缺项时引导还能自动出来。
        assertEquals(
            SetupGuideAutoOpenAction.None,
            setupGuideAutoOpenAction(
                alreadyShown = false,
                batteryUnrestricted = true,
                remaining = 0,
                onHome = true,
            ),
        )
        // 真差项且在首页：打开，打开后才消费。
        assertEquals(
            SetupGuideAutoOpenAction.Open,
            setupGuideAutoOpenAction(
                alreadyShown = false,
                batteryUnrestricted = true,
                remaining = 1,
                onHome = true,
            ),
        )
        // 电池状态未回/不在首页：等，不消费。
        assertEquals(
            SetupGuideAutoOpenAction.Wait,
            setupGuideAutoOpenAction(
                alreadyShown = false,
                batteryUnrestricted = null,
                remaining = 1,
                onHome = true,
            ),
        )
        assertEquals(
            SetupGuideAutoOpenAction.Wait,
            setupGuideAutoOpenAction(
                alreadyShown = false,
                batteryUnrestricted = true,
                remaining = 1,
                onHome = false,
            ),
        )
        // 已显示过：不再自动打开。
        assertEquals(
            SetupGuideAutoOpenAction.None,
            setupGuideAutoOpenAction(
                alreadyShown = true,
                batteryUnrestricted = true,
                remaining = 2,
                onHome = true,
            ),
        )
    }
}
