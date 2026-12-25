package li.gkd.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import li.gkd.app.ui.component.GkIcon
import li.gkd.app.ui.component.GkScaffold
import li.gkd.app.ui.component.dialogFillColor
import li.gkd.app.ui.component.glassSurface

// A desktop device profile supplies Android's bottom inset; Android uses native defaults.
val LocalHomeNavigationInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
fun GkHomeScaffold(
    page: ScaffoldExt,
    selectedTab: BottomNavItem,
    onSelectTab: (BottomNavItem) -> Unit,
) {
    GkScaffold(
        modifier = page.modifier,
        topBar = page.topBar,
        floatingActionButton = page.floatingActionButton,
        bottomBar = {
            // 悬浮玻璃胶囊导航：左右各 20dp 和首页各块对齐、距底部 12dp，避开手势条。
            Box(
                modifier =
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(
                            LocalHomeNavigationInsets.current ?: WindowInsets.navigationBars
                        )
                        .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
            ) {
                Row(
                    modifier =
                        Modifier.fillMaxWidth()
                            .glassSurface(RoundedCornerShape(32.dp), fill = dialogFillColor.copy(alpha = 0.94f))
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BottomNavItem.allSubObjects.forEach { item ->
                        val selected = item == selectedTab
                        Column(
                            modifier =
                                Modifier.weight(1f)
                                    .padding(horizontal = 4.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (selected) {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
                                        } else {
                                            androidx.compose.ui.graphics.Color.Transparent
                                        }
                                    )
                                    // 整项合并成一个无障碍节点，标签只读一遍，
                                    // 并带选中状态和标签页角色。
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Tab
                                        this.selected = selected
                                    }
                                    .clickable { onSelectTab(item) }
                                    .padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            GkIcon(
                                item.icon,
                                contentDescription = null,
                                tint =
                                    if (selected) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = item.label,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                maxLines = 1,
                                color =
                                    if (selected) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        content = page.content,
    )
}
