package li.gkd.app.ui.icon

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import li.gkd.app.resources.*
import org.jetbrains.compose.resources.painterResource

/**
 * DustanSkip 的 D 标：透明底 PNG 当遮罩，再叠绿渐变，首页和关于页共用。
 * 渐变色按批准的设计预览：#86EFAC → #22C55E → #15803D，对角线。
 * 桌面图标和通知栏图标不动（银黑），不在这里改。
 */
@Composable
fun GkDustanLogo(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(Res.drawable.dustan_d),
        contentDescription = null,
        modifier =
            modifier
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush =
                            Brush.linearGradient(
                                listOf(
                                    Color(0xFF86EFAC),
                                    Color(0xFF22C55E),
                                    Color(0xFF15803D),
                                ),
                            ),
                        blendMode = BlendMode.SrcIn,
                    )
                },
    )
}
