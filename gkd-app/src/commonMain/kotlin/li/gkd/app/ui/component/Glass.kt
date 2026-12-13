package li.gkd.app.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import li.gkd.app.ui.share.LocalDarkTheme

/**
 * 液态玻璃共用组件：全软件统一的玻璃卡片、页面背景、主次按钮与开关配色。
 * 只用半透明填充、渐变亮边和柔和投影，不引入第三方模糊库；
 * 背景色块用径向渐变模拟高斯模糊，滚动列表里的卡片不做任何模糊。
 */

val GlassShapeLarge = RoundedCornerShape(24.dp)
val GlassShapeSmall = RoundedCornerShape(16.dp)

/** 玻璃填充：浅色白 38%，深色白 12%，比之前更透。 */
val glassFillColor: Color
    @Composable get() = Color.White.copy(alpha = if (LocalDarkTheme.current) 0.12f else 0.38f)

/** 弹窗/菜单/抽屉填充：接近实色，不透底下文字，深浅主题都保证看清。 */
val dialogFillColor: Color
    @Composable
    get() = if (LocalDarkTheme.current) Color(0xFF14261C) else Color(0xFFF2FAF4)

/** 玻璃亮边：左上亮、右下淡的 1.5dp 渐变边框，亮度加重。 */
val glassBorderBrush: Brush
    @Composable
    get() =
        if (LocalDarkTheme.current) {
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.15f))
            )
        } else {
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.95f), Color.White.copy(alpha = 0.25f))
            )
        }

val glassBorderStroke: BorderStroke
    @Composable get() = BorderStroke(1.5.dp, glassBorderBrush)

/** 列表分隔线：浅色白 35%，深色白 18%。 */
val glassDividerColor: Color
    @Composable
    get() =
        if (LocalDarkTheme.current) Color.White.copy(alpha = 0.22f)
        else Color(0xFF166534).copy(alpha = 0.18f)

/**
 * 给已有容器套玻璃质感：柔和投影（仅浅色）、半透明填充、渐变亮边、顶部内侧高光线。
 * [fill] 可覆盖填充色（如紧急还原的红色淡底），边框仍走玻璃亮边。
 */
@Composable
fun Modifier.glassSurface(
    shape: Shape = GlassShapeLarge,
    fill: Color? = null,
    borderBrush: Brush? = null,
): Modifier {
    val isDark = LocalDarkTheme.current
    val fillColor = fill ?: glassFillColor
    val brush = borderBrush ?: glassBorderBrush
    return this
        .then(
            Modifier.shadow(
                elevation = if (isDark) 8.dp else 12.dp,
                shape = shape,
                ambientColor =
                    Color.Black.copy(alpha = if (isDark) 0.35f else 0.16f),
                spotColor = Color.Black.copy(alpha = if (isDark) 0.35f else 0.16f),
            )
        )
        .clip(shape)
        .background(fillColor)
        .border(1.5.dp, brush, shape)
        .drawWithContent {
            drawContent()
            // 顶部内侧 1dp 高光线，两端按圆角内缩。
            val inset = 24.dp.toPx()
            if (size.width > inset * 2) {
                drawLine(
                    color = Color.White.copy(alpha = if (isDark) 0.40f else 0.55f),
                    start = Offset(inset, 1.dp.toPx()),
                    end = Offset(size.width - inset, 1.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }
        }
}

/** 玻璃卡片容器，所有页面共用。 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = GlassShapeLarge,
    fill: Color? = null,
    borderBrush: Brush? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier =
            modifier
                .graphicsLayer {
                    val scale = if (pressed && onClick != null) 0.97f else 1f
                    scaleX = scale
                    scaleY = scale
                }
                .glassSurface(shape, fill, borderBrush)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = onClick,
                        )
                    } else {
                        Modifier
                    }
                )
                .padding(contentPadding)
    ) {
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            content = content,
        )
    }
}

/**
 * 页面背景：柔和渐变加两三个大色块（绿、青、淡黄），位置固定不随滚动。
 * 色块用径向渐变模拟约 80dp 高斯模糊，不做真实模糊以免拖慢滚动。
 */
@Composable
fun Modifier.glassBackground(): Modifier {
    val isDark = LocalDarkTheme.current
    return drawBehind {
        drawRect(
            brush =
                Brush.verticalGradient(
                    if (isDark) {
                        listOf(Color(0xFF04120C), Color(0xFF0E2E20))
                    } else {
                        listOf(Color(0xFFDFF5E7), Color(0xFFB9EAD0))
                    }
                )
        )
        val blobAlpha = if (isDark) 0.22f else 0.55f
        val radius = 320.dp.toPx() / 2 + 100.dp.toPx()
        fun blob(color: Color, center: Offset) {
            drawCircle(
                brush =
                    Brush.radialGradient(
                        listOf(color.copy(alpha = blobAlpha), Color.Transparent),
                        center = center,
                        radius = radius,
                    ),
                radius = radius,
                center = center,
            )
        }
        blob(Color(0xFF4ADE80), Offset(size.width * 0.08f, size.height * 0.02f))
        blob(Color(0xFF2DD4BF), Offset(size.width * 0.95f, size.height * 0.38f))
        blob(Color(0xFFFDE68A), Offset(size.width * 0.18f, size.height * 1.0f))
    }
}

/** 页面背景容器，所有页面共用。 */
@Composable
fun GlassBackground(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier = modifier.glassBackground()) {
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            content = content,
        )
    }
}

/** 主按钮：绿色实心，上半部白色 20% 渐变高光，圆角 999dp。 */
@Composable
fun GlassPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier =
            modifier.drawWithContent {
                drawContent()
                drawRect(
                    brush =
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.12f),
                                Color.Transparent,
                            ),
                            startY = 0f,
                            endY = size.height / 2,
                        )
                )
            },
        enabled = enabled,
        shape = RoundedCornerShape(999.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
    ) {
        content()
    }
}

/** 次要按钮：玻璃底加绿色文字。 */
@Composable
fun GlassSecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            modifier
                .glassSurface(RoundedCornerShape(999.dp))
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides
                MaterialTheme.colorScheme.primary
        ) {
            content()
        }
    }
}

/** 开关配色：滑块玻璃小圆球（白 90% 加亮边），轨道开启绿色、关闭玻璃色。 */
@Composable
fun glassSwitchColors(): SwitchColors {
    val isDark = LocalDarkTheme.current
    val primary = MaterialTheme.colorScheme.primary
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    return SwitchDefaults.colors(
        checkedThumbColor = if (isDark) Color(0xFF04170D) else Color.White,
        checkedTrackColor = primary,
        checkedBorderColor = primary,
        checkedIconColor = primary,
        uncheckedThumbColor = if (isDark) Color(0xFFC4E0D0) else Color.White,
        uncheckedTrackColor = onSurfaceVariant.copy(alpha = if (isDark) 0.35f else 0.30f),
        uncheckedBorderColor = onSurfaceVariant.copy(alpha = 0.70f),
        uncheckedIconColor = onSurfaceVariant,
        disabledCheckedThumbColor = onSurfaceVariant.copy(alpha = 0.60f),
        disabledCheckedTrackColor = primary.copy(alpha = 0.35f),
        disabledCheckedBorderColor = primary.copy(alpha = 0.35f),
        disabledUncheckedThumbColor = onSurfaceVariant.copy(alpha = 0.60f),
        disabledUncheckedTrackColor = onSurfaceVariant.copy(alpha = 0.18f),
        disabledUncheckedBorderColor = onSurfaceVariant.copy(alpha = 0.40f),
    )
}
