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
import kotlinx.coroutines.CancellationException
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
suspend fun DialogRequests.showSubscriptionUpdateResult(
    result: SubscriptionResult,
    subsId: Long? = null,
) {
    // A single-subscription refresh reports that subscription's own
    // failure, never the page-top aggregate (which only counts enabled
    // subscriptions and may hold another subscription's result).
    val state =
        if (subsId != null) {
            SubscriptionRepository.updateStates.value[subsId]
                ?: SubscriptionRepository.UpdateState()
        } else {
            val aggregate = SubscriptionRepository.updateState.value
            if (aggregate.failure == SubscriptionRepository.UpdateFailure.None) {
                // Fallback only among enabled, non-local
                // subscriptions: a disabled or local one's stale
                // failure is not this refresh's result.
                try {
                    SubscriptionRepository.fallbackFailureState()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                } ?: aggregate
            } else {
                aggregate
            }
        }
    val reason =
        when (state.failure) {
            SubscriptionRepository.UpdateFailure.Network ->
                getString(Res.string.subs_failure_network)
            SubscriptionRepository.UpdateFailure.Request ->
                getString(Res.string.subs_failure_request)
            SubscriptionRepository.UpdateFailure.Parse ->
                getString(Res.string.subs_failure_parse)
            SubscriptionRepository.UpdateFailure.Seed,
            SubscriptionRepository.UpdateFailure.Other ->
                getString(Res.string.subs_failure_other)
            SubscriptionRepository.UpdateFailure.None -> null
        }
    when (result) {
        is SubscriptionResult.Success -> {
            // 三种说法分清：真同步到新版才叫同步更新成功；查过但没新版
            // 只叫已检查；有失败且一条没同步成按更新失败报。
            val title =
                when {
                    result.count > 0 -> getString(Res.string.subs_synced_title)
                    result.failedCount > 0 ->
                        getString(Res.string.subscription_update_failed)
                    else -> getString(Res.string.subs_checked_title)
                }
            val body =
                buildString {
                    append(result.message().orEmpty())
                    if (result.failedCount > 0 && reason != null) {
                        if (isNotEmpty()) append('\n')
                        append(reason)
                    }
                }
            showMessage(title, body, compact = true)
        }
        is SubscriptionResult.Failure -> {
            val body =
                buildString {
                    append(result.message())
                    if (reason != null) append('\n').append(reason)
                }
            showMessage(getString(Res.string.subscription_update_failed), body, compact = true)
        }
        SubscriptionResult.Busy ->
            showMessage(
                getString(Res.string.subs_updating),
                result.message() ?: getString(Res.string.subscription_busy_retry),
                compact = true,
            )
    }
}
