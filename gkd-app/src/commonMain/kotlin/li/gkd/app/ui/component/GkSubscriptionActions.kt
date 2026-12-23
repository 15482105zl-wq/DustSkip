package li.gkd.app.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import li.gkd.app.resources.*
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.app.subscription.SubscriptionResult
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
fun RowScope.GkSubscriptionActions(
    matching: Boolean,
    onToggleMatching: () -> Unit,
    onSettings: () -> Unit,
    onAddAppRule: () -> Unit,
    onAddGlobalRule: () -> Unit,
    onMenuOpen: () -> Boolean = { true },
) {
    var expanded by remember { mutableStateOf(false) }
    if (expanded) LocalOverlayBackHandler.current { expanded = false }
    GkIconButton(
        imageVector = if (matching) GkIcons.FlashOn else GkIcons.FlashOff,
        animateMorph = true,
        colors =
            IconButtonDefaults.iconButtonColors(
                contentColor =
                    if (!matching) CheckboxDefaults.colors().checkedBoxColor
                    else LocalContentColor.current,
            ),
        contentDescription =
            stringResource(Res.string.rule_matching_label) +
                stringResource(if (matching) Res.string.enabled else Res.string.disabled),
        onClickLabel = stringResource(Res.string.switch_toggle),
        onClick = onToggleMatching,
    )
    GkIconButton(
        GkIcons.PageInfo,
        contentDescription = stringResource(Res.string.subscription_settings),
        onClickLabel = stringResource(Res.string.settings_dialog_open),
        onClick = onSettings,
    )
    Box {
        GkIconButton(
            GkIcons.MoreVert,
            contentDescription = stringResource(Res.string.more_actions),
            onClick = { expanded = onMenuOpen() },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.app_rule_add)) },
                onClick = {
                    expanded = false
                    onAddAppRule()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(Res.string.global_rule_add)) },
                onClick = {
                    expanded = false
                    onAddGlobalRule()
                },
            )
        }
    }
}


/** 订阅更新结果弹框：手动和下拉刷新成功、失败都弹，失败写明原因。 */
suspend fun DialogRequests.showSubscriptionUpdateResult(result: SubscriptionResult) {
    val state = SubscriptionRepository.updateState.value
    val reason =
        when (state.failure) {
            SubscriptionRepository.UpdateFailure.Network ->
                getString(Res.string.subs_failure_network)
            SubscriptionRepository.UpdateFailure.Request ->
                getString(Res.string.subs_failure_request)
            SubscriptionRepository.UpdateFailure.Parse ->
                getString(Res.string.subs_failure_parse)
            SubscriptionRepository.UpdateFailure.Other ->
                getString(Res.string.subs_failure_other)
            SubscriptionRepository.UpdateFailure.None -> null
        }
    when (result) {
        is SubscriptionResult.Success -> {
            val title =
                if (state.version > 0) {
                    getString(
                        Res.string.subs_updated_just_now_version,
                        state.version.toString(),
                    )
                } else {
                    getString(Res.string.subs_updated_just_now)
                }
            val body =
                buildString {
                    append(result.message() ?: getString(Res.string.updates_none))
                    if (result.failedCount > 0 && reason != null) {
                        append('\n').append(reason)
                    }
                }
            showMessage(title, body)
        }
        is SubscriptionResult.Failure -> {
            val body =
                buildString {
                    append(result.message())
                    if (reason != null) append('\n').append(reason)
                }
            showMessage(getString(Res.string.subscription_update_failed), body)
        }
        SubscriptionResult.Busy ->
            showMessage(
                getString(Res.string.subs_updating),
                result.message() ?: getString(Res.string.subscription_busy_retry),
            )
    }
}
