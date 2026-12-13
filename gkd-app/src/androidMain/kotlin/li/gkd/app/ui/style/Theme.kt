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
 * DustSkip 绿色主题：深浅两端都按绿色做，不跟随壁纸取色。
 * 动态取色已彻底关闭：这里不再读取 enableDynamicColor 设置值，已存了 true 的用户也不生效。
 */
private val LightColorScheme =
    lightColorScheme(
        primary = Color(0xFF15803D),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFBBF7D0),
        onPrimaryContainer = Color(0xFF052E16),
        secondary = Color(0xFF16A34A),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFDCFCE7),
        onSecondaryContainer = Color(0xFF052E16),
        tertiary = Color(0xFF0D9488),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFCCFBF1),
        onTertiaryContainer = Color(0xFF042F2E),
        background = Color(0xFFEAF7EF),
        onBackground = Color(0xFF0F2A1D),
        surface = Color(0xFFEAF7EF),
        onSurface = Color(0xFF0F2A1D),
        surfaceVariant = Color.White.copy(alpha = 0.35f),
        onSurfaceVariant = Color(0xFF4B6657),
        surfaceContainer = Color.White.copy(alpha = 0.55f),
        surfaceContainerLow = Color.White.copy(alpha = 0.40f),
        surfaceContainerHigh = Color.White.copy(alpha = 0.65f),
        surfaceContainerHighest = Color.White.copy(alpha = 0.75f),
        surfaceContainerLowest = Color.White.copy(alpha = 0.30f),
        outline = Color(0xFF8AA892),
        outlineVariant = Color.White.copy(alpha = 0.20f),
    )

private val DarkColorScheme =
    darkColorScheme(
        primary = Color(0xFF4ADE80),
        onPrimary = Color(0xFF04170D),
        primaryContainer = Color(0xFF166534),
        onPrimaryContainer = Color(0xFFDCFCE7),
        secondary = Color(0xFF22C55E),
        onSecondary = Color(0xFF04170D),
        secondaryContainer = Color(0xFF14532D),
        onSecondaryContainer = Color(0xFFBBF7D0),
        tertiary = Color(0xFF14B8A6),
        onTertiary = Color(0xFF04170D),
        tertiaryContainer = Color(0xFF134E4A),
        onTertiaryContainer = Color(0xFFCCFBF1),
        background = Color(0xFF06100C),
        onBackground = Color(0xFFE8F5EC),
        surface = Color(0xFF06100C),
        onSurface = Color(0xFFE8F5EC),
        surfaceVariant = Color.White.copy(alpha = 0.06f),
        onSurfaceVariant = Color(0xFF9DB8A8),
        surfaceContainer = Color.White.copy(alpha = 0.08f),
        surfaceContainerLow = Color.White.copy(alpha = 0.05f),
        surfaceContainerHigh = Color.White.copy(alpha = 0.11f),
        surfaceContainerHighest = Color.White.copy(alpha = 0.14f),
        surfaceContainerLowest = Color.White.copy(alpha = 0.03f),
        outline = Color(0xFF2E4B3C),
        outlineVariant = Color.White.copy(alpha = 0.10f),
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
