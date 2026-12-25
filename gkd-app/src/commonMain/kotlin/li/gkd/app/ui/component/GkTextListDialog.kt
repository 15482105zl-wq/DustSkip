package li.gkd.app.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun GkTextListDialog(
    onDismiss: () -> Unit,
    textList: List<Pair<String, () -> Unit>>,
    header: String? = null,
) {
    val textModifier = Modifier.fillMaxWidth().padding(16.dp)
    GkDialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = dialogFillColor,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
        ) {
            if (header != null) {
                Text(
                    text = header,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = textModifier,
                )
            }
            textList.forEach { (text, onClickItem) ->
                Text(
                    text = text,
                    modifier =
                        Modifier.clickable(
                                onClick = {
                                    onDismiss()
                                    onClickItem()
                                },
                            )
                            .then(textModifier),
                )
            }
        }
    }
}
