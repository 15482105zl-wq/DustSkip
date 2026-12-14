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
        primary = Color(0xFF166534),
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
        surfaceVariant = Color(0xFFDCEDE1),
        onSurfaceVariant = Color(0xFF4B6657),
        surfaceContainer = Color(0xFFE4F3E9),
        surfaceContainerLow = Color(0xFFEDF7F0),
        surfaceContainerHigh = Color(0xFFD9EDDF),
        surfaceContainerHighest = Color(0xFFCFE7D6),
        surfaceContainerLowest = Color(0xFFF4FBF6),
        outline = Color(0xFF8AA892),
        outlineVariant = Color(0xFFB9D2C0),
        error = Color(0xFFB3261E),
        onError = Color.White,
        errorContainer = Color(0xFFF9DEDC),
        onErrorContainer = Color(0xFF410E0B),
        inverseSurface = Color(0xFF0F2A1D),
        inverseOnSurface = Color(0xFFE8F5EC),
        inversePrimary = Color(0xFF86EFAC),
    )

private val DarkColorScheme =
    darkColorScheme(
        primary = Color(0xFF86EFAC),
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
        surfaceVariant = Color(0xFF1B2E23),
        onSurfaceVariant = Color(0xFFC4E0D0),
        surfaceContainer = Color(0xFF16261D),
        surfaceContainerLow = Color(0xFF122019),
        surfaceContainerHigh = Color(0xFF1C3025),
        surfaceContainerHighest = Color(0xFF233A2C),
        surfaceContainerLowest = Color(0xFF0C1811),
        outline = Color(0xFF2E4B3C),
        outlineVariant = Color(0xFF2E4B3C),
        error = Color(0xFFF2B8B5),
        onError = Color(0xFF601410),
        errorContainer = Color(0xFF8C1D18),
        onErrorContainer = Color(0xFFF9DEDC),
        inverseSurface = Color(0xFFE8F5EC),
        inverseOnSurface = Color(0xFF0F2A1D),
        inversePrimary = Color(0xFF166534),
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
