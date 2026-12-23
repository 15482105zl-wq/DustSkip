package li.gkd.app.ui.icon

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import li.gkd.app.resources.*
import org.jetbrains.compose.resources.painterResource

/** DustSkip 图标方案三：深色玻璃底、银色 D 加两道声波，关于页与桌面图标一致。 */
@Composable
fun GkDustanLogo(modifier: Modifier = Modifier) {
    Box(
        modifier =
            modifier
                .clip(RoundedCornerShape(22.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF2A303C), Color(0xFF11151D), Color(0xFF241E33))
                    )
                )
    ) {
        Image(
            painter = painterResource(Res.drawable.dustan_d),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
