package li.gkd.app.ui.page

import androidx.compose.runtime.Composable
import li.gkd.app.resources.*
import li.gkd.app.ui.component.GkTextListDialog
import org.jetbrains.compose.resources.stringResource

@Composable
fun GkShareAppDialog(
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    // 传 null 就不显示这一项：手机上没有咱们自己的商店页，
    // Google Play 那一项指向的是上游 GKD，不能留。
    onPlay: (() -> Unit)? = null,
) {
    GkTextListDialog(
        onDismiss = onDismiss,
        textList =
            listOfNotNull(
                stringResource(Res.string.action_share) to onShare,
                stringResource(Res.string.action_save_to_downloads) to onSave,
                onPlay?.let { stringResource(Res.string.google_play_label) to it },
            ),
    )
}
