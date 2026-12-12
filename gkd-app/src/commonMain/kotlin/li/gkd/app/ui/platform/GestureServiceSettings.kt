package li.gkd.app.ui.platform

import li.gkd.app.platform.PlatformResult

expect fun UiHost.openGestureServiceSettings(): PlatformResult<Unit>

/** 系统动画是否开启；关闭时首页动效一律不动，直接显示最终状态。 */
expect fun UiHost.animationsEnabled(): Boolean
