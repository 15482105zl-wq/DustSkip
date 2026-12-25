package li.gkd.app.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import li.gkd.app.model.Option
import li.gkd.app.ui.option.OptionIcon
import li.gkd.app.ui.style.itemPadding
import org.jetbrains.compose.resources.stringResource

@Composable
fun <T> GkTextMenu(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String? = null,
    option: Option<T>,
    onOptionChange: ((Option<T>) -> Unit),
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier =
            Modifier.clickable {
                    expanded = true
                }
                .fillMaxWidth()
                .let {
                    if (modifier == Modifier) {
                        it.padding(horizontal = 18.dp, vertical = 12.dp)
                    } else {
                        it.then(modifier)
                    }
                },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(option.labelResource),
                style = MaterialTheme.typography.bodyMedium,
            )
            GkIcon(
                imageVector = GkIcons.UnfoldMore,
            )
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                option.options.forEach { otherOption ->
                    val selected = otherOption.value == option.value
                    DropdownMenuItem(
                        modifier =
                            if (selected) Modifier.background(MaterialTheme.colorScheme.primaryContainer)
                            else Modifier,
                        leadingIcon =
                            if (otherOption is OptionIcon)
                                ({
                                    GkIcon(
                                        imageVector = otherOption.icon,
                                    )
                                })
                            else null,
                        text = {
                            Text(text = stringResource(otherOption.labelResource))
                        },
                        onClick = {
                            expanded = false
                            if (otherOption != option) {
                                onOptionChange(otherOption)
                            }
                        },
                    )
                }
            }
        }
    }
}
