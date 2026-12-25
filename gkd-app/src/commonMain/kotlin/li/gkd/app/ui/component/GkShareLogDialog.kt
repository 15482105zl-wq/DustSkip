package li.gkd.app.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import li.gkd.app.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
fun GkShareLogDialog(
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
) {
    GkDialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = dialogFillColor),
        ) {
            val modifier = Modifier.fillMaxWidth().padding(16.dp)
            Text(
                text = stringResource(Res.string.action_share),
                modifier = Modifier.clickable(onClick = onShare).then(modifier),
            )
            Text(
                text = stringResource(Res.string.action_save_to_downloads),
                modifier = Modifier.clickable(onClick = onSave).then(modifier),
            )
        }
    }
}

/** 导出日志前的隐私确认：继续导出才进分享/保存选择，取消直接关。 */
@Composable
fun GkExportLogConfirmDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    GkDialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = dialogFillColor),
        ) {
            Text(
                text = stringResource(Res.string.logs_export_privacy_notice),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = stringResource(Res.string.action_cancel),
                    modifier = Modifier.clickable(onClick = onDismiss).padding(12.dp),
                )
                Text(
                    text = stringResource(Res.string.logs_export_continue),
                    modifier = Modifier.clickable(onClick = onConfirm).padding(12.dp),
                )
            }
        }
    }
}
