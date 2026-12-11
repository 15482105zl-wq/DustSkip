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

/**
 * 首页卡片配色：绿色磨砂（半透明白填充 + 细亮边框，无阴影），深浅两端都按绿色做。
 * 填充深色白 0.10、浅色白 0.60；边框深色白 0.22、浅色 #15803D 0.18。
 * 质感参考 v2 已删的 GkGlassCard（半透明填充 + 细亮边框），只取卡片质感，不复活 v2 页面结构。
 */
val homeCardColors: CardColors
    @Composable
    get() =
        if (LocalDarkTheme.current) {
            CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.10f))
        } else {
            CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.60f))
        }

val homeCardBorder: BorderStroke
    @Composable
    get() =
        if (LocalDarkTheme.current) {
            BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
        } else {
            BorderStroke(1.dp, Color(0xFF15803D).copy(alpha = 0.18f))
        }

/**
 * 页面背景光晕：深浅两端都补，静态不做动画。
 * 深色先铺底色渐变（#07140E 到 #0B1F15），再叠两道绿光（#22C55E 0.22、#14B8A6 0.15）；
 * 浅色只叠一道绿光（#86EFAC 0.45）。
 */
@Composable
fun Modifier.glassBackdrop(): Modifier {
    val isDark = LocalDarkTheme.current
    return drawBehind {
        if (isDark) {
            drawRect(
                brush =
                    Brush.verticalGradient(
                        listOf(Color(0xFF07140E), Color(0xFF0B1F15)),
                    ),
            )
            drawCircle(
                brush =
                    Brush.radialGradient(
                        listOf(
                            Color(0xFF22C55E).copy(alpha = 0.22f),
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
                            Color(0xFF14B8A6).copy(alpha = 0.15f),
                            Color.Transparent,
                        ),
                    ),
                radius = size.width * 0.8f,
                center = Offset(size.width * 0.9f, size.height),
            )
        } else {
            drawCircle(
                brush =
                    Brush.radialGradient(
                        listOf(
                            Color(0xFF86EFAC).copy(alpha = 0.45f),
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
                            Color(0xFF86EFAC).copy(alpha = 0.45f),
                            Color.Transparent,
                        ),
                    ),
                radius = size.width * 0.8f,
                center = Offset(size.width * 0.9f, size.height),
            )
        }
    }
}
