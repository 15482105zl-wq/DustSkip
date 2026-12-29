package li.gkd.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import li.gkd.app.resources.*
import li.gkd.app.ui.component.GkIcons
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

sealed class BottomNavItem(
    val key: Int,
    val labelResource: StringResource,
    val icon: ImageVector,
) {
    val label: String
        @Composable get() = stringResource(labelResource)

    object Dashboard :
        BottomNavItem(
            key = 0,
            labelResource = Res.string.home_title,
            icon = GkIcons.Home,
        )

    object SkipAds :
        BottomNavItem(
            key = 1,
            labelResource = Res.string.skip_ads_title,
            icon = GkIcons.SkipNext,
        )

    object Speak :
        BottomNavItem(
            key = 2,
            labelResource = Res.string.speak_short_title,
            icon = GkIcons.VolumeUp,
        )

    object Settings :
        BottomNavItem(
            key = 3,
            labelResource = Res.string.settings_title,
            icon = GkIcons.LightMode,
        )

    companion object {
        // 底部标签只剩首页、设置；跳广告/朗读改首页五行点进独立页，
        // SkipAds/Speak 对象只留作标题与旧深链 tab 键兼容，不进底部栏。
        val allSubObjects by lazy { arrayOf(Dashboard, Settings) }
    }
}
