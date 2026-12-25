package li.gkd.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import li.gkd.app.ui.component.glassBorderStroke
import li.gkd.app.ui.share.LocalDarkTheme

/**
 * 首页卡片配色：绿色磨砂（半透明白填充 + 细亮边框，无阴影），深浅两端都按绿色做。
 * 填充深色白 0.08、浅色白 0.55；边框为左上亮、右下淡的渐变亮边。
 * 质感参考 v2 已删的 GkGlassCard（半透明填充 + 细亮边框），只取卡片质感，不复活 v2 页面结构。
 */
val homeCardColors: CardColors
    @Composable
    get() =
        if (LocalDarkTheme.current) {
            CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.08f))
        } else {
            CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.55f))
        }

val homeCardBorder: BorderStroke
    @Composable get() = glassBorderStroke

/**
 * 页面背景已由 GkScaffold 统一铺 GlassBackground，这里保留空实现，
 * 避免各页面再叠一层渐变把色块画重。
 */
@Composable
fun Modifier.glassBackdrop(): Modifier = this
