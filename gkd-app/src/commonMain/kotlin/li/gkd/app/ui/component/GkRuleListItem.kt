package li.gkd.app.ui.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import li.gkd.app.resources.*
import li.gkd.app.ui.share.LocalDarkTheme
import org.jetbrains.compose.resources.stringResource

@Composable
fun GkRuleListItem(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selectedMode: Boolean = false,
    selected: Boolean = false,
    highlighted: Boolean = false,
    selectable: Boolean = true,
    selectionEnabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    handlesLongPress: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onSelect: () -> Unit = {},
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable (Modifier) -> Unit)? = null,
    trailingInfo: (@Composable () -> Unit)? = null,
    // 一张大卡里的分隔线行：自己不画卡片底和边框，底色边框由 GkGroupedRow 分段画
    grouped: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val selectionLabel = stringResource(Res.string.selection_mode_enter)
    val containerColor by
        animateColorAsState(
            targetValue =
                if (selected || highlighted) MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                else glassFillColor,
            animationSpec = tween(durationMillis = 300),
            label = "Rule card background",
        )
    val rowContent: @Composable () -> Unit = {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .then(
                        if (!selectedMode || selectable) {
                            Modifier.combinedClickable(
                                interactionSource = interactionSource,
                                indication = LocalIndication.current,
                                enabled = !selectedMode || selectionEnabled,
                                onClick = if (selectedMode) onSelect else onClick,
                                onLongClick =
                                    if (handlesLongPress && selectable && selectionEnabled)
                                        onLongClick
                                    else null,
                                onClickLabel =
                                    if (selectedMode) stringResource(Res.string.selection_toggle)
                                    else
                                        stringResource(
                                            Res.string.details_view,
                                        ),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .semantics {
                        if (
                            !handlesLongPress &&
                                selectable &&
                                selectionEnabled &&
                                onLongClick != null
                        ) {
                            this.onLongClick(label = selectionLabel) {
                                onLongClick()
                                true
                            }
                        }
                        if (selectedMode && selectable) {
                            role = Role.Checkbox
                            this.selected = selected
                        }
                    }
                    .heightIn(min = 62.dp)
                    .padding(end = if (!selectedMode && trailing == null) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).padding(start = 14.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                leading?.invoke()
                Column(Modifier.weight(1f), content = content)
            }
            if (!selectedMode) trailingInfo?.invoke()
            // Include the switch's surrounding space in its hit target, up to the card edges.
            // 52 dp switch + 8 dp on either side matches the content inset.
            if (selectedMode || trailing != null) {
                Box(Modifier.width(68.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    if (selectedMode) {
                        if (selectable)
                            GkCheckbox(
                                selected,
                                onCheckedChange = null,
                                enabled = selectionEnabled,
                            )
                    } else {
                        trailing?.invoke(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
    if (grouped) {
        Box(
            modifier =
                modifier.fillMaxWidth()
                    .background(
                        if (selected || highlighted) containerColor else Color.Transparent,
                    ),
        ) {
            rowContent()
        }
    } else {
        Card(
            modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = containerColor),
            border = glassBorderStroke,
        ) {
            rowContent()
        }
    }
}

/**
 * 一张大卡分段行：长列表逐行懒加载，每行只画自己那段底色和左右边，
 * 首行补上边圆角、末行补下边圆角，行间分隔线，拼起来是一张卡。
 */
@Composable
fun GkGroupedRow(
    first: Boolean,
    last: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape =
        RoundedCornerShape(
            topStart = if (first) 24.dp else 0.dp,
            topEnd = if (first) 24.dp else 0.dp,
            bottomStart = if (last) 24.dp else 0.dp,
            bottomEnd = if (last) 24.dp else 0.dp,
        )
    val fill = glassFillColor
    // 分组大卡描边与其它玻璃卡对齐：1.5dp、比行间分隔线深一档。
    // 逐行懒加载拼卡没法给整卡加投影（每行投影会成条纹），只加强描边。
    val line =
        if (LocalDarkTheme.current) Color.White.copy(alpha = 0.32f)
        else Color(0xFF2E3440).copy(alpha = 0.22f)
    Column(
        modifier =
            modifier.fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(shape)
                .background(fill)
                .drawBehind {
                    val stroke = 1.5.dp.toPx()
                    val inset = stroke / 2
                    drawLine(line, Offset(inset, 0f), Offset(inset, size.height), stroke)
                    drawLine(
                        line,
                        Offset(size.width - inset, 0f),
                        Offset(size.width - inset, size.height),
                        stroke,
                    )
                    if (first) {
                        drawLine(line, Offset(0f, inset), Offset(size.width, inset), stroke)
                    }
                    if (last) {
                        drawLine(
                            line,
                            Offset(0f, size.height - inset),
                            Offset(size.width, size.height - inset),
                            stroke,
                        )
                    }
                },
    ) {
        content()
        if (!last) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 66.dp),
                color = glassDividerColor,
            )
        }
    }
}
