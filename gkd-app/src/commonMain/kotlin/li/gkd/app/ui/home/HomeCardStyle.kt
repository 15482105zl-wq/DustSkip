package li.gkd.app.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import li.gkd.app.ui.share.LocalDarkTheme
import li.gkd.app.ui.style.surfaceCardColors

/**
 * 首页卡片配色：深色模式保持原样；浅色模式用白色磨砂（半透明白 + 细边框，无阴影），
 * 质感参考 v2 已删的 GkGlassCard（半透明填充 + 细亮边框），只取卡片质感，不复活 v2 页面结构。
 */
val homeCardColors: CardColors
    @Composable
    get() =
        if (LocalDarkTheme.current) surfaceCardColors
        else CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.65f))

val homeCardBorder: BorderStroke?
    @Composable
    get() =
        if (LocalDarkTheme.current) null
        else BorderStroke(1.dp, Color.Black.copy(alpha = 0.08f))

/** 浅色模式首页底色：站内蓝紫光晕（v2 GkGlassBackground 的浅色版），透过磨砂卡片透出来。 */
fun Modifier.lightGlassBackdrop(): Modifier = drawBehind {
    drawCircle(
        brush =
            Brush.radialGradient(
                listOf(
                    Color(0xFF38bdf8).copy(alpha = 0.10f),
                    Color.Transparent,
                ),
            ),
        radius = size.width * 0.7f,
        center = Offset(size.width * 0.12f, 0f),
    )
    drawCircle(
        brush =
            Brush.radialGradient(
                listOf(
                    Color(0xFFa78bfa).copy(alpha = 0.08f),
                    Color.Transparent,
                ),
            ),
        radius = size.width * 0.8f,
        center = Offset(size.width * 0.9f, size.height),
    )
}
