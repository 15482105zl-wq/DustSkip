package li.gkd.app.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 磨砂玻璃背景：深色底 + 蓝紫光晕（网站配色 #0b0b14 / #38bdf8 / #a78bfa）。
 * 光晕用径向渐变画在内容下面，卡片半透明，透出底色即是磨砂感；
 * Compose 没有 backdrop-filter，不硬套 blur（minSdk 26，blur 只在 12+ 生效）。
 */
@Composable
fun GkGlassBackground(modifier: Modifier = Modifier) {
    Box(
        modifier =
            modifier.background(Color(0xFF0b0b14)).drawBehind {
                drawCircle(
                    brush =
                        Brush.radialGradient(
                            listOf(
                                Color(0xFF38bdf8).copy(alpha = 0.20f),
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
                                Color(0xFFa78bfa).copy(alpha = 0.18f),
                                Color.Transparent,
                            ),
                        ),
                    radius = size.width * 0.8f,
                    center = Offset(size.width * 0.9f, size.height),
                )
            },
    )
}

/** 磨砂玻璃卡片：半透明填充 + 细亮边框，无阴影。 */
@Composable
fun GkGlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.07f))
    val border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
    val elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    if (onClick != null) {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            elevation = elevation,
            border = border,
            onClick = onClick,
        ) {
            Column(Modifier.padding(contentPadding)) { content() }
        }
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            elevation = elevation,
            border = border,
        ) {
            Column(Modifier.padding(contentPadding)) { content() }
        }
    }
}

/** 磨砂按钮：半透明填充 + 亮边框；primary 用网站蓝。 */
@Composable
fun GkGlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        border =
            BorderStroke(
                1.dp,
                if (primary) Color(0xFF38bdf8).copy(alpha = 0.45f)
                else Color.White.copy(alpha = 0.20f),
            ),
        colors =
            ButtonDefaults.buttonColors(
                containerColor =
                    if (primary) Color(0xFF38bdf8).copy(alpha = 0.25f)
                    else Color.White.copy(alpha = 0.12f),
                contentColor = Color.White,
                disabledContainerColor = Color.White.copy(alpha = 0.05f),
                disabledContentColor = Color.White.copy(alpha = 0.4f),
            ),
    ) {
        Text(text)
    }
}
