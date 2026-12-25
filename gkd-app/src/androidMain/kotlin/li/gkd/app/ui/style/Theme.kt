package li.gkd.app.ui.style

import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowInsetsControllerCompat
import li.gkd.app.app
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.share.LocalIsTalkbackEnabled
import li.gkd.app.ui.theme.GkTheme
import li.gkd.app.ui.theme.rememberAppearance

/**
 * DustSkip 设计图主题：蓝灰银色，深浅两端同气质，不跟随壁纸取色。
 * 动态取色已彻底关闭：这里不再读取 enableDynamicColor 设置值，已存了 true 的用户也不生效。
 */
private val LightColorScheme =
    lightColorScheme(
        primary = Color(0xFF2E3440),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFDDE3EC),
        onPrimaryContainer = Color(0xFF1C222C),
        secondary = Color(0xFF5B6675),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE4E8F0),
        onSecondaryContainer = Color(0xFF232A35),
        tertiary = Color(0xFF7A7F98),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFE7E4F2),
        onTertiaryContainer = Color(0xFF2A2C3D),
        background = Color(0xFFE3E8F1),
        onBackground = Color(0xFF1D232E),
        surface = Color(0xFFE9EDF4),
        onSurface = Color(0xFF1D232E),
        surfaceVariant = Color(0xFFD8DEE9),
        // 次级文字加深：原 626B7A 在浅色背景上对比度约 4.38:1 不到 4.5，525B6A 约 5.58:1。
        onSurfaceVariant = Color(0xFF525B6A),
        surfaceContainer = Color(0xFFE7EBF2),
        surfaceContainerLow = Color(0xFFEDF0F6),
        surfaceContainerHigh = Color(0xFFDFE5EF),
        surfaceContainerHighest = Color(0xFFD3DBE8),
        surfaceContainerLowest = Color(0xFFF6F8FB),
        outline = Color(0xFF9AA5B5),
        outlineVariant = Color(0xFFC3CBD8),
        error = Color(0xFFB3261E),
        onError = Color.White,
        errorContainer = Color(0xFFF9DEDC),
        onErrorContainer = Color(0xFF410E0B),
        inverseSurface = Color(0xFF232A35),
        inverseOnSurface = Color(0xFFEDF0F6),
        inversePrimary = Color(0xFFD7DEE9),
    )

private val DarkColorScheme =
    darkColorScheme(
        primary = Color(0xFFD7DEE9),
        onPrimary = Color(0xFF171C24),
        primaryContainer = Color(0xFF39424F),
        onPrimaryContainer = Color(0xFFE6EBF3),
        secondary = Color(0xFFAEB9C9),
        onSecondary = Color(0xFF171C24),
        secondaryContainer = Color(0xFF2C3441),
        onSecondaryContainer = Color(0xFFDDE4EF),
        tertiary = Color(0xFFB9B4CC),
        onTertiary = Color(0xFF1E1F2B),
        tertiaryContainer = Color(0xFF38384A),
        onTertiaryContainer = Color(0xFFE7E4F2),
        background = Color(0xFF0B0E14),
        onBackground = Color(0xFFE9EDF4),
        surface = Color(0xFF11161F),
        onSurface = Color(0xFFE9EDF4),
        surfaceVariant = Color(0xFF232B38),
        onSurfaceVariant = Color(0xFFA9B3C2),
        surfaceContainer = Color(0xFF1A212D),
        surfaceContainerLow = Color(0xFF151B25),
        surfaceContainerHigh = Color(0xFF222B39),
        surfaceContainerHighest = Color(0xFF2B3546),
        surfaceContainerLowest = Color(0xFF0E131B),
        outline = Color(0xFF465365),
        outlineVariant = Color(0xFF333E4F),
        error = Color(0xFFF2B8B5),
        onError = Color(0xFF601410),
        errorContainer = Color(0xFF8C1D18),
        onErrorContainer = Color(0xFFF9DEDC),
        inverseSurface = Color(0xFFE9EDF4),
        inverseOnSurface = Color(0xFF1D232E),
        inversePrimary = Color(0xFF2E3440),
    )

@Composable
fun AppTheme(
    invertedTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    val appearance by rememberAppearance()
    val darkTheme = appearance.isDark(isSystemInDarkTheme(), invertedTheme)
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    val activity = LocalActivity.current
    if (activity != null) {
        LaunchedEffect(darkTheme) {
            // https://github.com/gkd-kit/gkd/pull/421
            WindowInsetsControllerCompat(activity.window, activity.window.decorView).apply {
                isAppearanceLightStatusBars = !darkTheme
                // 导航栏图标同样跟应用内主题走，不跟系统深浅走。
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
        val bg = colorScheme.background.toArgb()
        LaunchedEffect(darkTheme, bg) {
            activity.window.decorView.setBackgroundColor(bg)
        }
    }

    var isTalkbackEnabled by remember { mutableStateOf(app.a11yManager.isTouchExplorationEnabled) }
    DisposableEffect(null) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener {
            isTalkbackEnabled = it
        }
        app.a11yManager.addTouchExplorationStateChangeListener(listener)
        onDispose {
            app.a11yManager.removeTouchExplorationStateChangeListener(listener)
        }
    }
    CompositionLocalProvider(
        LocalDarkTheme provides darkTheme,
        LocalIsTalkbackEnabled provides isTalkbackEnabled,
    ) {
        GkTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
