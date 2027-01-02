package li.gkd.app.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkIcons
import li.gkd.app.ui.component.GkSwitch
import li.gkd.app.ui.style.itemHorizontalPadding

/**
 * 全页统一四件套（boss 2026-12-30 定版，以朗读页截图为准）：
 * 大圆圈状态、圆圈下一句说明、权限胶囊行、大卡片分隔线行、底部胶囊大按钮。
 * 圆圈尺寸公式与朗读页原样一致，各页共用同一组件，不再各画各的。
 */

/** 朗读页原公式：宽的 46% 与高的 24% 取小，夹在 104–176dp。入参为内容区宽高。 */
fun unifiedCircleSize(maxWidth: Dp, maxHeight: Dp): Dp =
    minOf(maxWidth * 0.46f, maxHeight * 0.24f).coerceIn(104.dp, 176.dp)

/**
 * 大圆圈：外圈半透、内圈渐变（朗读页原样）。[content] 非空时圆内放它
 * （首页今日跳过数字、忙碌转圈），否则放居中衬线状态字。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GkStatusCircle(
    text: String,
    active: Boolean,
    circleSize: Dp,
    compact: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    clickLabel: String? = null,
    longClickLabel: String? = null,
    description: String? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: (@Composable () -> Unit)? = null,
) {
    Box(
        modifier = modifier.size(circleSize)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), CircleShape)
            .then(
                if (description != null) {
                    Modifier.semantics(mergeDescendants = true) {
                        contentDescription = description
                    }
                } else {
                    Modifier
                },
            )
            .then(
                if (onClick != null) {
                    Modifier.combinedClickable(
                        enabled = enabled,
                        onClickLabel = clickLabel,
                        onLongClickLabel = longClickLabel,
                        onClick = onClick,
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(circleSize * 0.84f)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.surface,
                        ),
                    ),
                )
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (content != null) {
                content()
            } else {
                Text(
                    text = text,
                    color = if (active) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    // 圆圈只放短状态：长文案在圆圈下一句说明里。
                    // 这里再兜底缩字号，任何长状态都不裁剪成乱码。
                    fontSize = when {
                        text.length <= 3 -> if (compact) 24.sp else 28.sp
                        text.length <= 5 -> if (compact) 18.sp else 20.sp
                        else -> if (compact) 14.sp else 16.sp
                    },
                    fontFamily = FontFamily.Serif,
                    letterSpacing = if (text.length <= 3) 4.sp else 0.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 圆圈下一句说明（朗读页原样）。 */
@Composable
fun GkCircleHint(
    text: String,
    color: Color? = null,
    modifier: Modifier = Modifier,
    // No line cap by default: long hints (restore
    // outcomes, dial-test prompts) ellipsised their exit
    // instruction away at 2 lines, and the English text
    // still truncated at 4.
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = color ?: MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 权限胶囊行（朗读页通知使用权行原样）：左标题粗体，右状态。 */
@Composable
fun GkPermissionPillRow(
    title: String,
    status: String,
    granted: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(999.dp))
            .background(homeCardColors.containerColor)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                RoundedCornerShape(999.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = status,
            style = MaterialTheme.typography.bodyMedium,
            color = if (granted) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.error
            },
        )
    }
}

/** 大卡片（朗读页原样：24dp 圆角、玻璃色、细边框）。 */
@Composable
fun GkUnifiedCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = homeCardColors,
        border = homeCardBorder,
    ) {
        Column(content = content)
    }
}

@Composable
fun GkUnifiedDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
    )
}

/** 大卡分隔行：标题+副标题，右数值+箭头（朗读页原样）。 */
@Composable
fun GkUnifiedNavRow(
    title: String,
    subtitle: String,
    value: String = "",
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (value.isNotEmpty()) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        GkIcon(
            imageVector = GkIcons.KeyboardArrowRight,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            contentDescription = null,
        )
    }
}

/** 大卡分隔行：标题+副标题，右开关，整行可点（朗读页原样）。 */
@Composable
fun GkUnifiedSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.width(itemHorizontalPadding))
        GkSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

/** 底部胶囊大按钮（朗读页试听一条原样）；[containerColor] 给紧急恢复红。 */
@Composable
fun GkBottomPillButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color? = null,
    contentColor: Color? = null,
    onClick: () -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f),
        shape = RoundedCornerShape(50),
        colors = if (containerColor != null) {
            androidx.compose.material3.CardDefaults.cardColors(
                containerColor = containerColor,
                contentColor = contentColor ?: Color.White,
            )
        } else {
            homeCardColors
        },
        border = if (containerColor != null) null else homeCardBorder,
        onClick = { if (enabled) onClick() },
    ) {
        Box(
            Modifier.fillMaxWidth().padding(vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (containerColor != null) FontWeight.Bold else null,
            )
        }
    }
}

/** 页标题衬线大字（朗读页原样），各独立页共用。 */
@Composable
fun GkUnifiedTitle(text: String) {
    Text(
        text = text,
        fontFamily = FontFamily.Serif,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        modifier = Modifier.padding(start = 4.dp),
    )
}
