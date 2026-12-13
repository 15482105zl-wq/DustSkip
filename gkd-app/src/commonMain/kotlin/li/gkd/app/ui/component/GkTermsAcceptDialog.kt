package li.gkd.app.ui.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import li.gkd.app.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
fun GkTermsAcceptDialog(
    onAccept: suspend () -> Unit,
    onError: (Exception) -> Unit,
    onDisagree: () -> Unit,
) {
    var step by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val onAgree: () -> Unit = {
        if (step == 0) step = 1
        else
            scope.launch {
                try {
                    onAccept()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onError(e)
                }
            }
    }
    val modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp).verticalScroll(rememberScrollState())
    val stepDataList =
        arrayOf(
            stringResource(Res.string.terms_notice) to
                @Composable {
                    Text(
                        modifier = modifier,
                        text = stringResource(Res.string.terms_statement),
                    )
                },
            stringResource(Res.string.a11y_about) to
                @Composable {
                    Text(
                        modifier = modifier,
                        text = stringResource(Res.string.a11y_usage_description),
                    )
                },
        )

    GkAlertDialog(
        onDismissRequest = {},
        title = {
            Text(text = stepDataList[step].first)
        },
        text = stepDataList[step].second,
        confirmButton = {
            TextButton(onClick = onAgree) {
                Text(text = stringResource(Res.string.action_agree))
            }
        },
        dismissButton = {
            TextButton(onClick = onDisagree) {
                Text(text = stringResource(Res.string.action_disagree))
            }
        },
    )
}
